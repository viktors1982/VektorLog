package com.vektorlog.gps.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vektorlog.gps.data.model.AppThemeMode
import com.vektorlog.gps.data.model.CoordinateFormat
import com.vektorlog.gps.data.model.MapStyleMode
import com.vektorlog.gps.data.model.TrackColorMode
import com.vektorlog.gps.data.model.TrackingProfile
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.domain.CrashSensitivity
import com.vektorlog.gps.domain.PrivacyExportOptions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject

private val Context.vektorDataStore: DataStore<Preferences> by preferencesDataStore(name = "vektorlog_prefs")

data class VektorLogSettings(
    val themeMode: AppThemeMode = AppThemeMode.OLED_BLACK,
    val unitSystem: UnitSystem = UnitSystem.METRIC,
    val coordinateFormat: CoordinateFormat = CoordinateFormat.DECIMAL_DEGREES,
    val trackingProfile: TrackingProfile = TrackingProfile.BALANCED_SMART,
    val customIntervalMs: Long = 5_000L,
    val customMinDistanceM: Float = 8f,
    val maxAccuracyMeters: Float = 50f,
    val kalmanFilterEnabled: Boolean = true,
    val antiDriftEnabled: Boolean = true,
    val barometerFusionEnabled: Boolean = true,
    val autoPauseEnabled: Boolean = true,
    val autoPauseSpeedMps: Float = 0.45f,
    val autoPauseDelaySec: Int = 45,
    val autoSplitGapMinutes: Int = 30,
    val lowBatteryGuardEnabled: Boolean = true,
    val lowBatterySaverPct: Int = 20,
    val lowBatteryStopPct: Int = 10,
    val mapStyleMode: MapStyleMode = MapStyleMode.OFFLINE_TACTICAL,
    val onlineTilesAllowed: Boolean = false,
    val trackColorMode: TrackColorMode = TrackColorMode.SPEED,
    val privacyRedactionOnExport: Boolean = true,
    val floatingHudEnabled: Boolean = false,
    val floatingHudClickThrough: Boolean = false,
    val keepScreenOnLive: Boolean = false,
    val geofenceAlertsEnabled: Boolean = true,
    val autoResumeAfterBoot: Boolean = true,
    val onboardingCompleted: Boolean = false,
    val firstLaunchMs: Long = 0L,
    val trackingWasInterrupted: Boolean = false,
    val lastActiveTrackId: Long = -1L,
    val retentionDays: Int = 0, // 0 = keep forever
    val audioSplitCuesEnabled: Boolean = false,
    val audioSplitIntervalMeters: Int = 1_000,
    val offRouteAlertEnabled: Boolean = true,
    val offRouteAlertMeters: Float = 35f,
    val activeGhostTrackId: Long = -1L,
    // v3.0 Boost: Security, Safety, Privacy Obfuscation & Athlete Physiology
    val userWeightKg: Float = 75f,
    val spoofingSentinelEnabled: Boolean = true,
    val screenSecurityEnabled: Boolean = false,
    val appLockEnabled: Boolean = false,
    val appLockPinHash: String = "",
    val appLockTimeoutSec: Int = 60,
    val appLockFailedAttempts: Int = 0,
    val appLockLockedUntilMs: Long = 0L,
    val exportEndpointTrimMeters: Float = 0f,
    val exportGeoIndistinguishabilityMeters: Float = 0f,
    val exportStripTimestamps: Boolean = false,
    val crashDetectionEnabled: Boolean = false,
    val crashSensitivity: CrashSensitivity = CrashSensitivity.BALANCED,
    val deadManSwitchMinutes: Int = 0,
    val emergencyContactName: String = "",
    val emergencyContactPhone: String = ""
) {
    fun privacyExportOptions(): PrivacyExportOptions = PrivacyExportOptions(
        redactPrivacyZones = privacyRedactionOnExport,
        endpointTrimMeters = exportEndpointTrimMeters.toDouble().coerceAtLeast(0.0),
        geoIndistinguishabilityRadiusMeters = exportGeoIndistinguishabilityMeters.toDouble().coerceAtLeast(0.0),
        stripTimestamps = exportStripTimestamps
    )
    fun effectiveIntervalMs(): Long = when (trackingProfile) {
        TrackingProfile.CUSTOM -> customIntervalMs.coerceIn(1_000L, 120_000L)
        else -> trackingProfile.defaultIntervalMs
    }

    fun effectiveMinDistanceM(): Float = when (trackingProfile) {
        TrackingProfile.CUSTOM -> customMinDistanceM.coerceIn(0f, 500f)
        else -> trackingProfile.minDistanceMeters
    }

    fun effectiveMaxAccuracyM(): Float = when (trackingProfile) {
        TrackingProfile.CUSTOM -> maxAccuracyMeters.coerceIn(5f, 250f)
        else -> trackingProfile.maxAccuracyMeters
    }
}

class SettingsRepository(private val context: Context) {

    private val syncPrefs = context.getSharedPreferences("vektorlog_sync_cache", Context.MODE_PRIVATE)

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val UNIT_SYSTEM = stringPreferencesKey("unit_system")
        val COORD_FORMAT = stringPreferencesKey("coord_format")
        val TRACKING_PROFILE = stringPreferencesKey("tracking_profile")
        val CUSTOM_INTERVAL_MS = longPreferencesKey("custom_interval_ms")
        val CUSTOM_MIN_DIST_M = floatPreferencesKey("custom_min_dist_m")
        val MAX_ACCURACY_M = floatPreferencesKey("max_accuracy_m")
        val KALMAN_ENABLED = booleanPreferencesKey("kalman_enabled")
        val ANTI_DRIFT_ENABLED = booleanPreferencesKey("anti_drift_enabled")
        val BARO_FUSION_ENABLED = booleanPreferencesKey("baro_fusion_enabled")
        val AUTO_PAUSE_ENABLED = booleanPreferencesKey("auto_pause_enabled")
        val AUTO_PAUSE_SPEED = floatPreferencesKey("auto_pause_speed")
        val AUTO_PAUSE_DELAY_SEC = intPreferencesKey("auto_pause_delay_sec")
        val AUTO_SPLIT_GAP_MIN = intPreferencesKey("auto_split_gap_min")
        val LOW_BATT_GUARD = booleanPreferencesKey("low_batt_guard")
        val LOW_BATT_SAVER_PCT = intPreferencesKey("low_batt_saver_pct")
        val LOW_BATT_STOP_PCT = intPreferencesKey("low_batt_stop_pct")
        val MAP_STYLE = stringPreferencesKey("map_style")
        val ONLINE_TILES_ALLOWED = booleanPreferencesKey("online_tiles_allowed")
        val TRACK_COLOR_MODE = stringPreferencesKey("track_color_mode")
        val PRIVACY_REDACTION = booleanPreferencesKey("privacy_redaction")
        val FLOATING_HUD = booleanPreferencesKey("floating_hud")
        val FLOATING_HUD_CLICK_THROUGH = booleanPreferencesKey("floating_hud_click_through")
        val KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        val GEOFENCE_ALERTS = booleanPreferencesKey("geofence_alerts")
        val AUTO_RESUME_BOOT = booleanPreferencesKey("auto_resume_boot")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val FIRST_LAUNCH_MS = longPreferencesKey("first_launch_ms")
        val TRACKING_INTERRUPTED = booleanPreferencesKey("tracking_interrupted")
        val LAST_ACTIVE_TRACK_ID = longPreferencesKey("last_active_track_id")
        val RETENTION_DAYS = intPreferencesKey("retention_days")
        val AUDIO_SPLIT_CUES = booleanPreferencesKey("audio_split_cues")
        val AUDIO_SPLIT_INTERVAL_M = intPreferencesKey("audio_split_interval_m")
        val OFF_ROUTE_ALERT_ENABLED = booleanPreferencesKey("off_route_alert_enabled")
        val OFF_ROUTE_ALERT_METERS = floatPreferencesKey("off_route_alert_meters")
        val ACTIVE_GHOST_TRACK_ID = longPreferencesKey("active_ghost_track_id")
        val USER_WEIGHT_KG = floatPreferencesKey("user_weight_kg")
        val SPOOFING_SENTINEL = booleanPreferencesKey("spoofing_sentinel")
        val SCREEN_SECURITY = booleanPreferencesKey("screen_security")
        val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
        val APP_LOCK_PIN_HASH = stringPreferencesKey("app_lock_pin_hash")
        val APP_LOCK_TIMEOUT_SEC = intPreferencesKey("app_lock_timeout_sec")
        val APP_LOCK_FAILED_ATTEMPTS = intPreferencesKey("app_lock_failed_attempts")
        val APP_LOCK_LOCKED_UNTIL_MS = longPreferencesKey("app_lock_locked_until_ms")
        val EXPORT_ENDPOINT_TRIM_M = floatPreferencesKey("export_endpoint_trim_m")
        val EXPORT_GEO_INDIST_M = floatPreferencesKey("export_geo_indist_m")
        val EXPORT_STRIP_TIMESTAMPS = booleanPreferencesKey("export_strip_timestamps")
        val CRASH_DETECTION_ENABLED = booleanPreferencesKey("crash_detection_enabled")
        val CRASH_SENSITIVITY = stringPreferencesKey("crash_sensitivity")
        val DEAD_MAN_SWITCH_MIN = intPreferencesKey("dead_man_switch_min")
        val EMERGENCY_CONTACT_NAME = stringPreferencesKey("emergency_contact_name")
        val EMERGENCY_CONTACT_PHONE = stringPreferencesKey("emergency_contact_phone")
        val INTEGRITY_SEALS_JSON = stringPreferencesKey("integrity_seals_json")
    }

    val settingsFlow: Flow<VektorLogSettings> = context.vektorDataStore.data.map { prefs ->
        VektorLogSettings(
            themeMode = prefs[Keys.THEME_MODE]?.let { safeEnum(it, AppThemeMode.OLED_BLACK) }
                ?: AppThemeMode.OLED_BLACK,
            unitSystem = prefs[Keys.UNIT_SYSTEM]?.let { safeEnum(it, UnitSystem.METRIC) }
                ?: UnitSystem.METRIC,
            coordinateFormat = prefs[Keys.COORD_FORMAT]?.let { safeEnum(it, CoordinateFormat.DECIMAL_DEGREES) }
                ?: CoordinateFormat.DECIMAL_DEGREES,
            trackingProfile = prefs[Keys.TRACKING_PROFILE]?.let { safeEnum(it, TrackingProfile.BALANCED_SMART) }
                ?: TrackingProfile.BALANCED_SMART,
            customIntervalMs = prefs[Keys.CUSTOM_INTERVAL_MS] ?: 5_000L,
            customMinDistanceM = prefs[Keys.CUSTOM_MIN_DIST_M] ?: 8f,
            maxAccuracyMeters = prefs[Keys.MAX_ACCURACY_M] ?: 50f,
            kalmanFilterEnabled = prefs[Keys.KALMAN_ENABLED] ?: true,
            antiDriftEnabled = prefs[Keys.ANTI_DRIFT_ENABLED] ?: true,
            barometerFusionEnabled = prefs[Keys.BARO_FUSION_ENABLED] ?: true,
            autoPauseEnabled = prefs[Keys.AUTO_PAUSE_ENABLED] ?: true,
            autoPauseSpeedMps = prefs[Keys.AUTO_PAUSE_SPEED] ?: 0.45f,
            autoPauseDelaySec = prefs[Keys.AUTO_PAUSE_DELAY_SEC] ?: 45,
            autoSplitGapMinutes = prefs[Keys.AUTO_SPLIT_GAP_MIN] ?: 30,
            lowBatteryGuardEnabled = prefs[Keys.LOW_BATT_GUARD] ?: true,
            lowBatterySaverPct = prefs[Keys.LOW_BATT_SAVER_PCT] ?: 20,
            lowBatteryStopPct = prefs[Keys.LOW_BATT_STOP_PCT] ?: 10,
            mapStyleMode = prefs[Keys.MAP_STYLE]?.let { safeEnum(it, MapStyleMode.OFFLINE_TACTICAL) }
                ?: MapStyleMode.OFFLINE_TACTICAL,
            onlineTilesAllowed = prefs[Keys.ONLINE_TILES_ALLOWED] ?: false,
            trackColorMode = prefs[Keys.TRACK_COLOR_MODE]?.let { safeEnum(it, TrackColorMode.SPEED) }
                ?: TrackColorMode.SPEED,
            privacyRedactionOnExport = prefs[Keys.PRIVACY_REDACTION] ?: true,
            floatingHudEnabled = prefs[Keys.FLOATING_HUD] ?: false,
            floatingHudClickThrough = prefs[Keys.FLOATING_HUD_CLICK_THROUGH] ?: false,
            keepScreenOnLive = prefs[Keys.KEEP_SCREEN_ON] ?: false,
            geofenceAlertsEnabled = prefs[Keys.GEOFENCE_ALERTS] ?: true,
            autoResumeAfterBoot = prefs[Keys.AUTO_RESUME_BOOT] ?: true,
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false,
            firstLaunchMs = prefs[Keys.FIRST_LAUNCH_MS] ?: 0L,
            trackingWasInterrupted = prefs[Keys.TRACKING_INTERRUPTED] ?: false,
            lastActiveTrackId = prefs[Keys.LAST_ACTIVE_TRACK_ID] ?: -1L,
            retentionDays = prefs[Keys.RETENTION_DAYS] ?: 0,
            audioSplitCuesEnabled = prefs[Keys.AUDIO_SPLIT_CUES] ?: false,
            audioSplitIntervalMeters = prefs[Keys.AUDIO_SPLIT_INTERVAL_M] ?: 1_000,
            offRouteAlertEnabled = prefs[Keys.OFF_ROUTE_ALERT_ENABLED] ?: true,
            offRouteAlertMeters = prefs[Keys.OFF_ROUTE_ALERT_METERS] ?: 35f,
            activeGhostTrackId = prefs[Keys.ACTIVE_GHOST_TRACK_ID] ?: -1L,
            userWeightKg = prefs[Keys.USER_WEIGHT_KG] ?: 75f,
            spoofingSentinelEnabled = prefs[Keys.SPOOFING_SENTINEL] ?: true,
            screenSecurityEnabled = prefs[Keys.SCREEN_SECURITY] ?: false,
            appLockEnabled = prefs[Keys.APP_LOCK_ENABLED] ?: false,
            appLockPinHash = prefs[Keys.APP_LOCK_PIN_HASH] ?: "",
            appLockTimeoutSec = prefs[Keys.APP_LOCK_TIMEOUT_SEC] ?: 60,
            appLockFailedAttempts = prefs[Keys.APP_LOCK_FAILED_ATTEMPTS] ?: 0,
            appLockLockedUntilMs = prefs[Keys.APP_LOCK_LOCKED_UNTIL_MS] ?: 0L,
            exportEndpointTrimMeters = prefs[Keys.EXPORT_ENDPOINT_TRIM_M] ?: 0f,
            exportGeoIndistinguishabilityMeters = prefs[Keys.EXPORT_GEO_INDIST_M] ?: 0f,
            exportStripTimestamps = prefs[Keys.EXPORT_STRIP_TIMESTAMPS] ?: false,
            crashDetectionEnabled = prefs[Keys.CRASH_DETECTION_ENABLED] ?: false,
            crashSensitivity = prefs[Keys.CRASH_SENSITIVITY]?.let { safeEnum(it, CrashSensitivity.BALANCED) }
                ?: CrashSensitivity.BALANCED,
            deadManSwitchMinutes = prefs[Keys.DEAD_MAN_SWITCH_MIN] ?: 0,
            emergencyContactName = prefs[Keys.EMERGENCY_CONTACT_NAME] ?: "",
            emergencyContactPhone = prefs[Keys.EMERGENCY_CONTACT_PHONE] ?: ""
        )
    }

    suspend fun getCurrentSettings(): VektorLogSettings = settingsFlow.first()

    fun getCachedThemeMode(): AppThemeMode {
        val raw = syncPrefs.getString("theme_mode", AppThemeMode.OLED_BLACK.name)
        return safeEnum(raw, AppThemeMode.OLED_BLACK)
    }

    fun getCachedOnboardingCompleted(): Boolean =
        syncPrefs.getBoolean("onboarding_done", false)

    fun getCachedAppLockEnabled(): Boolean =
        syncPrefs.getBoolean("app_lock_enabled", false) &&
            !syncPrefs.getString("app_lock_pin_hash", "").isNullOrBlank()

    fun getCachedAppLockPinHash(): String =
        syncPrefs.getString("app_lock_pin_hash", "") ?: ""

    fun getCachedAppLockFailedAttempts(): Int =
        syncPrefs.getInt("app_lock_failed_attempts", 0).coerceAtLeast(0)

    fun getCachedAppLockLockedUntilMs(): Long =
        syncPrefs.getLong("app_lock_locked_until_ms", 0L).coerceAtLeast(0L)

    fun getCachedScreenSecurityEnabled(): Boolean =
        syncPrefs.getBoolean("screen_security", false)

    fun getCachedUnitSystem(): UnitSystem {
        val raw = syncPrefs.getString("unit_system", UnitSystem.METRIC.name)
        return safeEnum(raw, UnitSystem.METRIC)
    }

    suspend fun recordFirstLaunchIfNeeded() {
        context.vektorDataStore.edit { prefs ->
            if ((prefs[Keys.FIRST_LAUNCH_MS] ?: 0L) == 0L) {
                prefs[Keys.FIRST_LAUNCH_MS] = System.currentTimeMillis()
            }
        }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        syncPrefs.edit().putString("theme_mode", mode.name).apply()
        context.vektorDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setUnitSystem(unitSystem: UnitSystem) {
        syncPrefs.edit().putString("unit_system", unitSystem.name).apply()
        context.vektorDataStore.edit { it[Keys.UNIT_SYSTEM] = unitSystem.name }
    }

    suspend fun setCoordinateFormat(format: CoordinateFormat) {
        context.vektorDataStore.edit { it[Keys.COORD_FORMAT] = format.name }
    }

    suspend fun setTrackingProfile(profile: TrackingProfile) {
        context.vektorDataStore.edit { it[Keys.TRACKING_PROFILE] = profile.name }
    }

    suspend fun setCustomTrackingParams(intervalMs: Long, minDistanceM: Float, maxAccuracyM: Float) {
        context.vektorDataStore.edit {
            it[Keys.CUSTOM_INTERVAL_MS] = intervalMs.coerceIn(1_000L, 120_000L)
            it[Keys.CUSTOM_MIN_DIST_M] = minDistanceM.coerceIn(0f, 500f)
            it[Keys.MAX_ACCURACY_M] = maxAccuracyM.coerceIn(5f, 250f)
        }
    }

    suspend fun setKalmanFilterEnabled(enabled: Boolean) {
        context.vektorDataStore.edit { it[Keys.KALMAN_ENABLED] = enabled }
    }

    suspend fun setAntiDriftEnabled(enabled: Boolean) {
        context.vektorDataStore.edit { it[Keys.ANTI_DRIFT_ENABLED] = enabled }
    }

    suspend fun setBarometerFusionEnabled(enabled: Boolean) {
        context.vektorDataStore.edit { it[Keys.BARO_FUSION_ENABLED] = enabled }
    }

    suspend fun setAutoPause(enabled: Boolean, speedMps: Float? = null, delaySec: Int? = null) {
        context.vektorDataStore.edit {
            it[Keys.AUTO_PAUSE_ENABLED] = enabled
            if (speedMps != null) it[Keys.AUTO_PAUSE_SPEED] = speedMps.coerceIn(0.1f, 3.0f)
            if (delaySec != null) it[Keys.AUTO_PAUSE_DELAY_SEC] = delaySec.coerceIn(10, 300)
        }
    }

    suspend fun setAutoSplitGapMinutes(minutes: Int) {
        context.vektorDataStore.edit { it[Keys.AUTO_SPLIT_GAP_MIN] = minutes.coerceIn(0, 240) }
    }

    suspend fun setLowBatteryGuard(enabled: Boolean, saverPct: Int? = null, stopPct: Int? = null) {
        context.vektorDataStore.edit {
            it[Keys.LOW_BATT_GUARD] = enabled
            val nextSaver = (saverPct ?: it[Keys.LOW_BATT_SAVER_PCT] ?: 20).coerceIn(10, 40)
            val nextStop = (stopPct ?: it[Keys.LOW_BATT_STOP_PCT] ?: 10).coerceIn(5, (nextSaver - 2).coerceAtLeast(5))
            if (saverPct != null) it[Keys.LOW_BATT_SAVER_PCT] = nextSaver
            if (stopPct != null || nextStop != (it[Keys.LOW_BATT_STOP_PCT] ?: 10)) {
                it[Keys.LOW_BATT_STOP_PCT] = nextStop
            }
        }
    }

    suspend fun setMapStyleMode(style: MapStyleMode) {
        context.vektorDataStore.edit { it[Keys.MAP_STYLE] = style.name }
    }

    suspend fun setOnlineTilesAllowed(allowed: Boolean) {
        context.vektorDataStore.edit {
            it[Keys.ONLINE_TILES_ALLOWED] = allowed
            if (!allowed) {
                it[Keys.MAP_STYLE] = MapStyleMode.OFFLINE_TACTICAL.name
            }
        }
    }

    suspend fun setTrackColorMode(mode: TrackColorMode) {
        context.vektorDataStore.edit { it[Keys.TRACK_COLOR_MODE] = mode.name }
    }

    suspend fun setPrivacyRedactionOnExport(enabled: Boolean) {
        context.vektorDataStore.edit { it[Keys.PRIVACY_REDACTION] = enabled }
    }

    suspend fun setFloatingHud(enabled: Boolean, clickThrough: Boolean? = null) {
        context.vektorDataStore.edit {
            it[Keys.FLOATING_HUD] = enabled
            if (clickThrough != null) it[Keys.FLOATING_HUD_CLICK_THROUGH] = clickThrough
        }
    }

    suspend fun setKeepScreenOnLive(enabled: Boolean) {
        context.vektorDataStore.edit { it[Keys.KEEP_SCREEN_ON] = enabled }
    }

    suspend fun setGeofenceAlertsEnabled(enabled: Boolean) {
        context.vektorDataStore.edit { it[Keys.GEOFENCE_ALERTS] = enabled }
    }

    suspend fun setAutoResumeAfterBoot(enabled: Boolean) {
        context.vektorDataStore.edit { it[Keys.AUTO_RESUME_BOOT] = enabled }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        syncPrefs.edit().putBoolean("onboarding_done", completed).apply()
        context.vektorDataStore.edit { it[Keys.ONBOARDING_DONE] = completed }
    }

    suspend fun setTrackingInterrupted(interrupted: Boolean, activeTrackId: Long? = null) {
        context.vektorDataStore.edit {
            it[Keys.TRACKING_INTERRUPTED] = interrupted
            if (activeTrackId != null) it[Keys.LAST_ACTIVE_TRACK_ID] = activeTrackId
        }
    }

    suspend fun setRetentionDays(days: Int) {
        context.vektorDataStore.edit { it[Keys.RETENTION_DAYS] = days.coerceAtLeast(0) }
    }

    suspend fun setAudioSplitCues(enabled: Boolean, intervalMeters: Int? = null) {
        context.vektorDataStore.edit {
            it[Keys.AUDIO_SPLIT_CUES] = enabled
            if (intervalMeters != null) {
                it[Keys.AUDIO_SPLIT_INTERVAL_M] = intervalMeters.coerceIn(250, 10_000)
            }
        }
    }

    suspend fun setOffRouteAlert(enabled: Boolean, thresholdMeters: Float? = null) {
        context.vektorDataStore.edit {
            it[Keys.OFF_ROUTE_ALERT_ENABLED] = enabled
            if (thresholdMeters != null) {
                it[Keys.OFF_ROUTE_ALERT_METERS] = thresholdMeters.coerceIn(15f, 250f)
            }
        }
    }

    suspend fun setActiveGhostTrackId(trackId: Long) {
        context.vektorDataStore.edit { it[Keys.ACTIVE_GHOST_TRACK_ID] = trackId }
    }

    suspend fun setUserWeightKg(weightKg: Float) {
        context.vektorDataStore.edit { it[Keys.USER_WEIGHT_KG] = weightKg.coerceIn(35f, 180f) }
    }

    suspend fun setSpoofingSentinelEnabled(enabled: Boolean) {
        context.vektorDataStore.edit { it[Keys.SPOOFING_SENTINEL] = enabled }
    }

    suspend fun setScreenSecurityEnabled(enabled: Boolean) {
        syncPrefs.edit().putBoolean("screen_security", enabled).apply()
        context.vektorDataStore.edit { it[Keys.SCREEN_SECURITY] = enabled }
    }

    suspend fun setAppPinLock(enabled: Boolean, pinHash: String? = null, timeoutSec: Int? = null) {
        val currentHash = pinHash ?: getCurrentSettings().appLockPinHash
        val effectiveEnabled = enabled && currentHash.isNotBlank()
        syncPrefs.edit()
            .putBoolean("app_lock_enabled", effectiveEnabled)
            .putString("app_lock_pin_hash", currentHash)
            .apply {
                if (pinHash != null) {
                    putInt("app_lock_failed_attempts", 0)
                    putLong("app_lock_locked_until_ms", 0L)
                }
            }
            .apply()
        context.vektorDataStore.edit {
            it[Keys.APP_LOCK_ENABLED] = effectiveEnabled
            if (pinHash != null) {
                it[Keys.APP_LOCK_PIN_HASH] = pinHash
                it[Keys.APP_LOCK_FAILED_ATTEMPTS] = 0
                it[Keys.APP_LOCK_LOCKED_UNTIL_MS] = 0L
            }
            if (timeoutSec != null) it[Keys.APP_LOCK_TIMEOUT_SEC] = timeoutSec.coerceIn(0, 1800)
        }
    }

    suspend fun updateAppLockAttemptState(failedAttempts: Int, lockedUntilEpochMs: Long) {
        val safeFails = failedAttempts.coerceAtLeast(0)
        val safeUntil = lockedUntilEpochMs.coerceAtLeast(0L)
        syncPrefs.edit()
            .putInt("app_lock_failed_attempts", safeFails)
            .putLong("app_lock_locked_until_ms", safeUntil)
            .apply()
        context.vektorDataStore.edit {
            it[Keys.APP_LOCK_FAILED_ATTEMPTS] = safeFails
            it[Keys.APP_LOCK_LOCKED_UNTIL_MS] = safeUntil
        }
    }

    suspend fun setExportObfuscation(
        endpointTrimMeters: Float? = null,
        geoIndistMeters: Float? = null,
        stripTimestamps: Boolean? = null
    ) {
        context.vektorDataStore.edit {
            if (endpointTrimMeters != null) {
                it[Keys.EXPORT_ENDPOINT_TRIM_M] = endpointTrimMeters.coerceIn(0f, 5_000f)
            }
            if (geoIndistMeters != null) {
                it[Keys.EXPORT_GEO_INDIST_M] = geoIndistMeters.coerceIn(0f, 1_000f)
            }
            if (stripTimestamps != null) {
                it[Keys.EXPORT_STRIP_TIMESTAMPS] = stripTimestamps
            }
        }
    }

    suspend fun setCrashDetection(enabled: Boolean, sensitivity: CrashSensitivity? = null) {
        context.vektorDataStore.edit {
            it[Keys.CRASH_DETECTION_ENABLED] = enabled
            if (sensitivity != null) it[Keys.CRASH_SENSITIVITY] = sensitivity.name
        }
    }

    suspend fun setDeadManSwitchMinutes(minutes: Int) {
        context.vektorDataStore.edit { it[Keys.DEAD_MAN_SWITCH_MIN] = minutes.coerceIn(0, 720) }
    }

    suspend fun setEmergencyContact(name: String, phone: String) {
        context.vektorDataStore.edit {
            it[Keys.EMERGENCY_CONTACT_NAME] = name.trim().take(64)
            it[Keys.EMERGENCY_CONTACT_PHONE] = phone.trim().take(32)
        }
    }

    /**
     * Separate tamper-evident integrity seal ledger (stored in DataStore independent of Room SQLite)
     * mapping trackId -> SHA-256 chain+Merkle seal hex.
     */
    suspend fun saveTrackIntegritySeal(trackId: Long, sealHex: String) {
        context.vektorDataStore.edit { prefs ->
            val map = runCatching { JSONObject(prefs[Keys.INTEGRITY_SEALS_JSON] ?: "{}") }.getOrElse { JSONObject() }
            map.put(trackId.toString(), sealHex)
            prefs[Keys.INTEGRITY_SEALS_JSON] = map.toString()
        }
    }

    suspend fun getTrackIntegritySeal(trackId: Long): String? {
        val raw = context.vektorDataStore.data.first()[Keys.INTEGRITY_SEALS_JSON] ?: return null
        val map = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        return map.optString(trackId.toString(), "").takeIf { it.isNotBlank() }
    }

    suspend fun removeTrackIntegritySeal(trackId: Long) {
        context.vektorDataStore.edit { prefs ->
            val raw = prefs[Keys.INTEGRITY_SEALS_JSON] ?: return@edit
            val map = runCatching { JSONObject(raw) }.getOrNull() ?: return@edit
            map.remove(trackId.toString())
            prefs[Keys.INTEGRITY_SEALS_JSON] = map.toString()
        }
    }

    private inline fun <reified T : Enum<T>> safeEnum(name: String?, fallback: T): T {
        if (name.isNullOrBlank()) return fallback
        return runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)
    }
}
