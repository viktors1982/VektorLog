package com.vektorlog.gps.domain

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

data class UtmCoordinate(
    val zoneNumber: Int,
    val zoneLetter: Char,
    val eastingMeters: Double,
    val northingMeters: Double,
    val isNorthernHemisphere: Boolean
) {
    fun format(): String = String.format(
        Locale.US,
        "%d%c %06dE %07dN",
        zoneNumber,
        zoneLetter,
        eastingMeters.toLong().coerceAtLeast(0L),
        northingMeters.toLong().coerceAtLeast(0L)
    )
}

/**
 * Offline Tactical Search & Rescue (SAR) Coordinate Grid Engine:
 * - WGS84 Transverse Mercator UTM (Zones 1..60, latitude bands C..X, Norway/Svalbard exceptions)
 * - MGRS (Military Grid Reference System) 100km square + configurable 1m..10km precision
 * - Open Location Code (Google Plus Codes) full encoder & decoder (RFC/Apache-2.0 open specification)
 */
object TacticalGridEngine {

    private const val WGS84_A = 6_378_137.0
    private const val WGS84_F = 1.0 / 298.257223563
    private const val WGS84_E2 = WGS84_F * (2.0 - WGS84_F)
    private const val WGS84_EP2 = WGS84_E2 / (1.0 - WGS84_E2)
    private const val UTM_K0 = 0.9996

    private const val LAT_BANDS = "CDEFGHJKLMNPQRSTUVWX"
    private const val MGRS_COL_SETS = "ABCDEFGHJKLMNPQRSTUVWXYZ" // 24 letters (3 sets of 8)
    private const val MGRS_ROW_SET_ODD = "ABCDEFGHJKLMNPQRSTUV"  // 20 letters (odd zones)
    private const val MGRS_ROW_SET_EVEN = "FGHJKLMNPQRSTUVABCDE" // 20 letters (even zones)

    // Open Location Code (Plus Codes) specification constants
    private const val OLC_ALPHABET = "23456789CFGHJMPQRVWX"
    private const val OLC_BASE = 20
    private const val OLC_SEPARATOR = '+'
    private const val OLC_SEPARATOR_POS = 8
    private const val OLC_GRID_ROWS = 5
    private const val OLC_GRID_COLS = 4

    /**
     * Converts WGS84 (latitude, longitude) to UTM projection.
     * Valid for latitudes [-80.0, +84.0]; returns null in UPS polar zones.
     */
    fun toUtm(latitude: Double, longitude: Double): UtmCoordinate? {
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        if (latitude < -80.0 || latitude > 84.0) return null

        val lon = GeoMath.normalizeLon(longitude)
        val zone = computeUtmZone(latitude, lon)
        val band = computeUtmBand(latitude) ?: return null

        val latRad = Math.toRadians(latitude)
        val lonRad = Math.toRadians(lon)
        val lonOriginDeg = (zone - 1) * 6.0 - 180.0 + 3.0
        val lonOriginRad = Math.toRadians(lonOriginDeg)

        val sinLat = sin(latRad)
        val cosLat = cos(latRad)
        val tanLat = tan(latRad)

        val n = WGS84_A / sqrt(1.0 - WGS84_E2 * sinLat * sinLat)
        val t = tanLat * tanLat
        val c = WGS84_EP2 * cosLat * cosLat
        val a = cosLat * (lonRad - lonOriginRad)

        val e4 = WGS84_E2 * WGS84_E2
        val e6 = e4 * WGS84_E2
        val m = WGS84_A * (
            (1.0 - WGS84_E2 / 4.0 - 3.0 * e4 / 64.0 - 5.0 * e6 / 256.0) * latRad -
                (3.0 * WGS84_E2 / 8.0 + 3.0 * e4 / 32.0 + 45.0 * e6 / 1024.0) * sin(2.0 * latRad) +
                (15.0 * e4 / 256.0 + 45.0 * e6 / 1024.0) * sin(4.0 * latRad) -
                (35.0 * e6 / 3072.0) * sin(6.0 * latRad)
            )

        val a2 = a * a
        val a3 = a2 * a
        val a4 = a2 * a2
        val a5 = a4 * a
        val a6 = a4 * a2

        val easting = UTM_K0 * n * (
            a +
                (1.0 - t + c) * a3 / 6.0 +
                (5.0 - 18.0 * t + t * t + 72.0 * c - 58.0 * WGS84_EP2) * a5 / 120.0
            ) + 500_000.0

        var northing = UTM_K0 * (
            m + n * tanLat * (
                a2 / 2.0 +
                    (5.0 - t + 9.0 * c + 4.0 * c * c) * a4 / 24.0 +
                    (61.0 - 58.0 * t + t * t + 600.0 * c - 330.0 * WGS84_EP2) * a6 / 720.0
                )
            )

        if (latitude < 0.0) {
            northing += 10_000_000.0
        }

        return UtmCoordinate(
            zoneNumber = zone,
            zoneLetter = band,
            eastingMeters = easting,
            northingMeters = northing,
            isNorthernHemisphere = latitude >= 0.0
        )
    }

    /**
     * Converts WGS84 (latitude, longitude) to a formatted MGRS grid string.
     * [precisionDigits] = 5 -> 1m precision (default), 4 -> 10m, 3 -> 100m, 2 -> 1km, 1 -> 10km.
     * Falls back to polar UPS note outside [-80°, +84°].
     */
    fun toMgrs(latitude: Double, longitude: Double, precisionDigits: Int = 5): String {
        if (!latitude.isFinite() || !longitude.isFinite()) return "—"
        val utm = toUtm(latitude, longitude) ?: return String.format(
            Locale.US,
            "UPS %.4f, %.4f",
            latitude,
            longitude
        )
        val digits = precisionDigits.coerceIn(1, 5)
        val setNumber = (utm.zoneNumber - 1) % 3 // 0 -> A-H, 1 -> J-R, 2 -> S-Z
        val col100k = floor(utm.eastingMeters / 100_000.0).toInt().coerceIn(1, 8)
        val colChar = MGRS_COL_SETS[setNumber * 8 + (col100k - 1)]

        val rowSet = if (utm.zoneNumber % 2 == 1) MGRS_ROW_SET_ODD else MGRS_ROW_SET_EVEN
        val row100k = (floor(utm.northingMeters / 100_000.0).toLong() % 20L + 20L).toInt() % 20
        val rowChar = rowSet[row100k]

        val divisor = 10.0.pow(5 - digits)
        val eRem = (utm.eastingMeters % 100_000.0 + 100_000.0) % 100_000.0
        val nRem = (utm.northingMeters % 100_000.0 + 100_000.0) % 100_000.0
        val maxVal = 10.0.pow(digits).toInt() - 1
        val eInt = floor(eRem / divisor).toInt().coerceIn(0, maxVal)
        val nInt = floor(nRem / divisor).toInt().coerceIn(0, maxVal)

        val fmt = "%0${digits}d"
        return String.format(
            Locale.US,
            "%02d%c %c%c $fmt $fmt",
            utm.zoneNumber,
            utm.zoneLetter,
            colChar,
            rowChar,
            eInt,
            nInt
        )
    }

    /**
     * Encodes WGS84 (latitude, longitude) into a standard Open Location Code (Plus Code).
     * [codeLength] = 10 gives ~14m x 14m cell; 11 gives ~3m x 3m precision (default 11 for SAR).
     */
    fun encodePlusCode(latitude: Double, longitude: Double, codeLength: Int = 11): String {
        if (!latitude.isFinite() || !longitude.isFinite()) return "—"
        val len = codeLength.coerceIn(10, 15)
        var lat = latitude.coerceIn(-90.0, 90.0)
        // Clip exactly 90°N slightly inward per OLC spec so index stays within [0, 19]
        if (lat >= 90.0) lat = 90.0 - 1e-7
        var lon = GeoMath.normalizeLon(longitude)
        if (lon >= 180.0) lon = -180.0

        // Shift to positive space [0, 180] x [0, 360] and work in integer scaled grid units
        val gridResLat = 8000.0 * 3125.0 // 20^3 * 5^5 = 25,000,000 units per degree
        val gridResLon = 8000.0 * 1024.0 // 20^3 * 4^5 = 8,192,000 units per degree
        val maxLatVal = 180L * 25_000_000L - 1L
        val maxLonVal = 360L * 8_192_000L - 1L
        var latVal = floor((lat + 90.0) * gridResLat + 1e-6).toLong().coerceIn(0L, maxLatVal)
        var lonVal = floor((lon + 180.0) * gridResLon + 1e-6).toLong().coerceIn(0L, maxLonVal)

        val chars = CharArray(len + 1) // includes '+'
        // Grid refinement digits (positions 10..14 -> indices 11..15 in chars with '+')
        val gridDigits = (len - 10).coerceAtLeast(0)
        for (i in 4 downTo 0) {
            val r = (latVal % OLC_GRID_ROWS).toInt()
            val c = (lonVal % OLC_GRID_COLS).toInt()
            latVal /= OLC_GRID_ROWS
            lonVal /= OLC_GRID_COLS
            if (i < gridDigits) {
                chars[11 + i] = OLC_ALPHABET[r * OLC_GRID_COLS + c]
            }
        }

        // Pairwise base-20 digits (5 pairs = 10 characters, with '+' after index 8)
        for (pair in 4 downTo 0) {
            val latDigit = (latVal % OLC_BASE).toInt()
            val lonDigit = (lonVal % OLC_BASE).toInt()
            latVal /= OLC_BASE
            lonVal /= OLC_BASE

            val latPos = pair * 2 + if (pair * 2 >= OLC_SEPARATOR_POS) 1 else 0
            val lonPos = pair * 2 + 1 + if (pair * 2 + 1 >= OLC_SEPARATOR_POS) 1 else 0
            chars[latPos] = OLC_ALPHABET[latDigit]
            chars[lonPos] = OLC_ALPHABET[lonDigit]
        }
        chars[OLC_SEPARATOR_POS] = OLC_SEPARATOR
        return String(chars)
    }

    /**
     * Decodes a full Open Location Code (Plus Code, length >= 10) back to its center [GeoPoint].
     */
    fun decodePlusCode(rawCode: String): GeoPoint? {
        val cleaned = rawCode.trim().uppercase(Locale.US)
        if (cleaned.count { it == OLC_SEPARATOR } != 1) return null
        val plusIdx = cleaned.indexOf(OLC_SEPARATOR)
        if (plusIdx != OLC_SEPARATOR_POS) return null
        val code = cleaned.replace("+", "")
        if (code.length < 10) return null

        var lat = 0.0
        var lon = 0.0
        var latPlace = 20.0
        var lonPlace = 20.0

        val pairChars = minOf(code.length, 10)
        var i = 0
        while (i + 1 < pairChars) {
            val latIdx = OLC_ALPHABET.indexOf(code[i])
            val lonIdx = OLC_ALPHABET.indexOf(code[i + 1])
            if (latIdx < 0 || lonIdx < 0) return null
            lat += latIdx * latPlace
            lon += lonIdx * lonPlace
            if (i + 2 < pairChars) {
                latPlace /= OLC_BASE
                lonPlace /= OLC_BASE
            }
            i += 2
        }

        // Optional grid refinement chars beyond 10
        var latHeight = latPlace
        var lonWidth = lonPlace
        for (g in 10 until code.length) {
            val idx = OLC_ALPHABET.indexOf(code[g])
            if (idx < 0) return null
            val row = idx / OLC_GRID_COLS
            val col = idx % OLC_GRID_COLS
            latHeight /= OLC_GRID_ROWS
            lonWidth /= OLC_GRID_COLS
            lat += row * latHeight
            lon += col * lonWidth
        }

        val centerLat = (lat + latHeight / 2.0) - 90.0
        val centerLon = (lon + lonWidth / 2.0) - 180.0
        if (abs(centerLat) > 90.0001 || abs(centerLon) > 180.0001) return null
        return GeoPoint(centerLat.coerceIn(-90.0, 90.0), GeoMath.normalizeLon(centerLon))
    }

    private fun computeUtmZone(lat: Double, lon: Double): Int {
        var zone = (floor((lon + 180.0) / 6.0).toInt() % 60 + 60) % 60 + 1
        // Special UTM zone exceptions for SW Norway & Svalbard
        if (lat >= 56.0 && lat < 64.0 && lon >= 3.0 && lon < 12.0) {
            zone = 32
        } else if (lat >= 72.0 && lat < 84.0) {
            zone = when {
                lon >= 0.0 && lon < 9.0 -> 31
                lon >= 9.0 && lon < 21.0 -> 33
                lon >= 21.0 && lon < 33.0 -> 35
                lon >= 33.0 && lon < 42.0 -> 37
                else -> zone
            }
        }
        return zone.coerceIn(1, 60)
    }

    private fun computeUtmBand(lat: Double): Char? {
        if (lat < -80.0 || lat > 84.0) return null
        val idx = floor((lat + 80.0) / 8.0).toInt().coerceIn(0, LAT_BANDS.lastIndex)
        return LAT_BANDS[idx]
    }
}
