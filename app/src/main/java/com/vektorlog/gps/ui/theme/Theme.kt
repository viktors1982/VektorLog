package com.vektorlog.gps.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.vektorlog.gps.data.model.AppThemeMode
import com.vektorlog.gps.data.model.GnssConstellation
import com.vektorlog.gps.data.model.TransportMode

object VektorColors {
    val Cyan = Color(0xFF00E5FF)
    val Emerald = Color(0xFF10B981)
    val Amber = Color(0xFFF59E0B)
    val Coral = Color(0xFFFF5252)
    val Violet = Color(0xFFA855F7)
    val Sky = Color(0xFF38BDF8)
    val OledSurface = Color(0xFF0A0F14)
    val OledCard = Color(0xFF101821)
    val OledBorder = Color(0xFF1C2C3B)

    fun forTransportMode(mode: TransportMode): Color = when (mode) {
        TransportMode.WALKING -> Emerald
        TransportMode.RUNNING -> Amber
        TransportMode.CYCLING -> Cyan
        TransportMode.DRIVING -> Sky
        TransportMode.TRANSIT -> Violet
        TransportMode.FLIGHT -> Coral
        TransportMode.STATIONARY -> Color(0xFF64748B)
        TransportMode.UNKNOWN -> Color(0xFF94A3B8)
    }

    fun forConstellation(c: GnssConstellation): Color = when (c) {
        GnssConstellation.GPS -> Cyan
        GnssConstellation.GALILEO -> Emerald
        GnssConstellation.GLONASS -> Coral
        GnssConstellation.BEIDOU -> Amber
        GnssConstellation.QZSS -> Violet
        GnssConstellation.IRNSS -> Color(0xFFFB7185)
        GnssConstellation.SBAS -> Color(0xFF94A3B8)
        GnssConstellation.UNKNOWN -> Color(0xFF64748B)
    }

    fun speedGradientColor(speedMps: Float): Color {
        val kmh = (speedMps * 3.6f).coerceIn(0f, 120f)
        return when {
            kmh < 6f -> Color(0xFF10B981)   // Walking emerald
            kmh < 18f -> Color(0xFF00E5FF)  // Run / bike cyan
            kmh < 45f -> Color(0xFF38BDF8)  // Urban sky blue
            kmh < 85f -> Color(0xFFF59E0B)  // Fast amber
            else -> Color(0xFFFF5252)       // Highway coral
        }
    }

    fun gradeGradientColor(gradePct: Float): Color = when {
        gradePct < -5f -> Color(0xFF38BDF8)
        gradePct < -1.5f -> Color(0xFF00E5FF)
        gradePct <= 1.5f -> Color(0xFF10B981)
        gradePct <= 5f -> Color(0xFFF59E0B)
        else -> Color(0xFFFF5252)
    }

    fun accuracyGradientColor(accuracyM: Float): Color = when {
        accuracyM <= 6f -> Emerald
        accuracyM <= 15f -> Cyan
        accuracyM <= 30f -> Amber
        else -> Coral
    }

    fun altitudeGradientColor(altM: Double, minAlt: Double, maxAlt: Double): Color {
        val span = (maxAlt - minAlt).coerceAtLeast(10.0)
        val frac = ((altM - minAlt) / span).toFloat().coerceIn(0f, 1f)
        return when {
            frac < 0.25f -> Color(0xFF0EA5E9)
            frac < 0.50f -> Color(0xFF10B981)
            frac < 0.75f -> Color(0xFFF59E0B)
            else -> Color(0xFFFF5252)
        }
    }
}

private val OledColorScheme = darkColorScheme(
    primary = VektorColors.Cyan,
    onPrimary = Color(0xFF00242A),
    primaryContainer = Color(0xFF062C36),
    onPrimaryContainer = Color(0xFFA6F4FF),
    secondary = VektorColors.Emerald,
    onSecondary = Color(0xFF00291B),
    secondaryContainer = Color(0xFF062E22),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = VektorColors.Amber,
    onTertiary = Color(0xFF2B1900),
    background = Color.Black,
    onBackground = Color(0xFFECF3F8),
    surface = Color.Black,
    onSurface = Color(0xFFECF3F8),
    surfaceVariant = VektorColors.OledCard,
    onSurfaceVariant = Color(0xFF9FB3C4),
    outline = VektorColors.OledBorder,
    error = VektorColors.Coral
)

private val DarkColorScheme = darkColorScheme(
    primary = VektorColors.Cyan,
    onPrimary = Color(0xFF00242A),
    primaryContainer = Color(0xFF0B3542),
    onPrimaryContainer = Color(0xFFA6F4FF),
    secondary = VektorColors.Emerald,
    onSecondary = Color(0xFF00291B),
    secondaryContainer = Color(0xFF0B3829),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = VektorColors.Amber,
    background = Color(0xFF0B1117),
    onBackground = Color(0xFFECF3F8),
    surface = Color(0xFF0E161E),
    onSurface = Color(0xFFECF3F8),
    surfaceVariant = Color(0xFF172330),
    onSurfaceVariant = Color(0xFFA3B8C8),
    outline = Color(0xFF27394A),
    error = VektorColors.Coral
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF00687A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB3EBFA),
    onPrimaryContainer = Color(0xFF001F26),
    secondary = Color(0xFF047857),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD1FAE5),
    onSecondaryContainer = Color(0xFF022C22),
    tertiary = Color(0xFFD97706),
    background = Color(0xFFF6F9FC),
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE7EFF6),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626)
)

@Composable
fun VektorLogTheme(
    themeMode: AppThemeMode,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()

    val colors = when (themeMode) {
        AppThemeMode.OLED_BLACK -> OledColorScheme
        AppThemeMode.DARK -> DarkColorScheme
        AppThemeMode.LIGHT -> LightColorScheme
        AppThemeMode.SYSTEM -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (systemDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else {
                if (systemDark) DarkColorScheme else LightColorScheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colors,
        content = content
    )
}
