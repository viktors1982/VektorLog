package com.vektorlog.gps.ui

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vektorlog.gps.R
import com.vektorlog.gps.data.model.AppThemeMode
import com.vektorlog.gps.data.model.CoordinateFormat
import com.vektorlog.gps.data.model.GeofenceEventType
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TrackColorMode
import com.vektorlog.gps.data.model.TrackingProfile
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.data.model.WaypointCategory
import com.vektorlog.gps.domain.PacingStrategy
import com.vektorlog.gps.domain.ReadinessZone
import com.vektorlog.gps.domain.TrailDifficulty

@StringRes
fun TransportMode.labelRes(): Int = when (this) {
    TransportMode.UNKNOWN -> R.string.mode_unknown
    TransportMode.STATIONARY -> R.string.mode_stationary
    TransportMode.WALKING -> R.string.mode_walking
    TransportMode.RUNNING -> R.string.mode_running
    TransportMode.CYCLING -> R.string.mode_cycling
    TransportMode.DRIVING -> R.string.mode_driving
    TransportMode.TRANSIT -> R.string.mode_transit
    TransportMode.FLIGHT -> R.string.mode_flight
}

@StringRes
fun TrackColorMode.labelRes(): Int = when (this) {
    TrackColorMode.SPEED -> R.string.color_mode_speed
    TrackColorMode.ALTITUDE -> R.string.color_mode_altitude
    TrackColorMode.GRADE -> R.string.color_mode_grade
    TrackColorMode.MODE -> R.string.color_mode_mode
    TrackColorMode.ACCURACY -> R.string.color_mode_accuracy
    TrackColorMode.SOLID -> R.string.color_mode_solid
}

@StringRes
fun WaypointCategory.labelRes(): Int = when (this) {
    WaypointCategory.POI -> R.string.wpt_cat_poi
    WaypointCategory.PARKING -> R.string.wpt_cat_parking
    WaypointCategory.PHOTO -> R.string.wpt_cat_photo
    WaypointCategory.HAZARD -> R.string.wpt_cat_hazard
    WaypointCategory.CAMP -> R.string.wpt_cat_camp
    WaypointCategory.FUEL -> R.string.wpt_cat_fuel
    WaypointCategory.FOOD -> R.string.wpt_cat_food
    WaypointCategory.WATER -> R.string.wpt_cat_water
    WaypointCategory.VIEWPOINT -> R.string.wpt_cat_viewpoint
    WaypointCategory.NOTE -> R.string.wpt_cat_note
}

@StringRes
fun PlaceCategory.labelRes(): Int = when (this) {
    PlaceCategory.HOME -> R.string.place_cat_home
    PlaceCategory.WORK -> R.string.place_cat_work
    PlaceCategory.GYM -> R.string.place_cat_gym
    PlaceCategory.FAVORITE -> R.string.place_cat_favorite
    PlaceCategory.PRIVACY_ONLY -> R.string.place_cat_privacy_only
    PlaceCategory.OTHER -> R.string.place_cat_other
}

@StringRes
fun GeofenceEventType.labelRes(): Int = when (this) {
    GeofenceEventType.ENTER -> R.string.geofence_entered
    GeofenceEventType.EXIT -> R.string.geofence_exited
}

@StringRes
fun AppThemeMode.labelRes(): Int = when (this) {
    AppThemeMode.SYSTEM -> R.string.theme_system
    AppThemeMode.DARK -> R.string.theme_dark
    AppThemeMode.OLED_BLACK -> R.string.theme_oled
    AppThemeMode.LIGHT -> R.string.theme_light
}

@StringRes
fun UnitSystem.labelRes(): Int = when (this) {
    UnitSystem.METRIC -> R.string.unit_metric
    UnitSystem.IMPERIAL -> R.string.unit_imperial
    UnitSystem.NAUTICAL -> R.string.unit_nautical
}

@StringRes
fun CoordinateFormat.labelRes(): Int = when (this) {
    CoordinateFormat.DECIMAL_DEGREES -> R.string.coord_decimal
    CoordinateFormat.DMS -> R.string.coord_dms
    CoordinateFormat.DDM -> R.string.coord_ddm
}

@Composable
fun TrackingProfile.localizedLabel(customIntervalSec: Long? = null): String = when (this) {
    TrackingProfile.ULTRA_PRECISION -> stringResource(R.string.profile_ultra)
    TrackingProfile.SPORT -> stringResource(R.string.profile_sport)
    TrackingProfile.BALANCED_SMART -> stringResource(R.string.profile_smart)
    TrackingProfile.BATTERY_SAVER -> stringResource(R.string.profile_saver)
    TrackingProfile.TIMELINE_PASSIVE -> stringResource(R.string.profile_timeline)
    TrackingProfile.CUSTOM -> if (customIntervalSec != null) {
        stringResource(R.string.profile_custom_sec, customIntervalSec)
    } else {
        stringResource(R.string.profile_custom)
    }
}

@StringRes
fun fogRankLabelRes(rankTitleKey: String): Int = when (rankTitleKey) {
    "Cartographer" -> R.string.fog_rank_cartographer
    "Navigator" -> R.string.fog_rank_navigator
    "Pathfinder" -> R.string.fog_rank_pathfinder
    "Wayfarer" -> R.string.fog_rank_wayfarer
    "Explorer" -> R.string.fog_rank_explorer
    else -> R.string.fog_rank_scout
}

fun WaypointCategory.localizedLabel(context: Context): String = context.getString(labelRes())

fun PlaceCategory.localizedLabel(context: Context): String = context.getString(labelRes())

@StringRes
fun TrailDifficulty.labelRes(): Int = when (this) {
    TrailDifficulty.EASY -> R.string.trail_diff_easy
    TrailDifficulty.MODERATE -> R.string.trail_diff_moderate
    TrailDifficulty.STRENUOUS -> R.string.trail_diff_strenuous
    TrailDifficulty.ALPINE -> R.string.trail_diff_alpine
}

@StringRes
fun PacingStrategy.labelRes(): Int = when (this) {
    PacingStrategy.NEGATIVE_SPLIT -> R.string.pacing_negative_split
    PacingStrategy.EVEN_PACING -> R.string.pacing_even
    PacingStrategy.POSITIVE_SPLIT -> R.string.pacing_positive_split
    PacingStrategy.INSUFFICIENT_DATA -> R.string.pacing_insufficient
}

@StringRes
fun ReadinessZone.labelRes(): Int = when (this) {
    ReadinessZone.FRESH_PEAK -> R.string.readiness_fresh
    ReadinessZone.OPTIMAL_BUILDING -> R.string.readiness_optimal
    ReadinessZone.HIGH_LOAD_CAUTION -> R.string.readiness_caution
    ReadinessZone.OVERREACHING_RISK -> R.string.readiness_overreach
    ReadinessZone.DETRAINING_LOW -> R.string.readiness_low
}
