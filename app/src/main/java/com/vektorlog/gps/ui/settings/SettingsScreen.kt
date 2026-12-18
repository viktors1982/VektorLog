package com.vektorlog.gps.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogContainer
import com.vektorlog.gps.data.model.AppThemeMode
import com.vektorlog.gps.data.model.CoordinateFormat
import com.vektorlog.gps.data.model.TrackingProfile
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.domain.AppSecurityLockEngine
import com.vektorlog.gps.domain.CrashSensitivity
import com.vektorlog.gps.domain.EncryptedVaultEngine
import com.vektorlog.gps.domain.PassphraseStrength
import com.vektorlog.gps.domain.StorageHealthEngine
import com.vektorlog.gps.domain.VaultDecryptResult
import com.vektorlog.gps.service.LocationTrackerService
import com.vektorlog.gps.service.VektorLogTileService
import com.vektorlog.gps.ui.labelRes
import com.vektorlog.gps.ui.localizedLabel
import com.vektorlog.gps.ui.theme.VektorColors
import com.vektorlog.gps.util.AppLanguage
import com.vektorlog.gps.util.AppLocaleManager
import com.vektorlog.gps.util.AppShortcutsManager
import com.vektorlog.gps.widget.VektorLogGlanceWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SettingsScreen(
    container: VektorLogContainer,
    modifier: Modifier = Modifier,
    onRequestImmediateLock: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val settingsRepo = container.settingsRepository
    val trackingRepo = container.trackingRepository
    val settings by settingsRepo.settingsFlow.collectAsStateWithLifecycle(VektorLogSettings())
    val allTracks by trackingRepo.allTracksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val storageHealth = remember(allTracks) { StorageHealthEngine.analyze(allTracks) }

    var currentLanguage by remember { mutableStateOf(AppLocaleManager.getCurrentLanguage(context)) }
    var tileCacheBytes by remember { mutableLongStateOf(0L) }
    var diagRefreshTick by remember { mutableIntStateOf(0) }
    var isImporting by remember { mutableStateOf(false) }

    // v3.0 Security / Vault / Safety Dialog states
    var showPinDialog by remember { mutableStateOf(false) }
    var newPinInput by remember { mutableStateOf("") }
    var confirmPinInput by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf(false) }

    var showExportVaultDialog by remember { mutableStateOf(false) }
    var vaultExportPass by remember { mutableStateOf("") }
    var vaultExportConfirm by remember { mutableStateOf("") }
    var vaultExportError by remember { mutableStateOf(false) }

    var pendingVaultJson by remember { mutableStateOf<Pair<String, String>?>(null) } // (content, displayName)
    var vaultImportPass by remember { mutableStateOf("") }
    var vaultImportError by remember { mutableStateOf(false) }
    var isVaultBusy by remember { mutableStateOf(false) }

    var showContactDialog by remember { mutableStateOf(false) }
    var contactNameInput by remember { mutableStateOf("") }
    var contactPhoneInput by remember { mutableStateOf("") }

    var weightSliderKg by remember(settings.userWeightKg) {
        mutableFloatStateOf(settings.userWeightKg.coerceIn(40f, 140f))
    }

    // Local slider state to prevent spamming DataStore on every drag pixel
    var customIntervalSliderSec by remember(settings.customIntervalMs) {
        mutableFloatStateOf((settings.customIntervalMs / 1000L).toFloat().coerceIn(1f, 60f))
    }
    var customMinDistSliderM by remember(settings.customMinDistanceM) {
        mutableFloatStateOf(settings.customMinDistanceM.coerceIn(0f, 100f))
    }
    var maxAccSliderM by remember(settings.maxAccuracyMeters) {
        mutableFloatStateOf(settings.maxAccuracyMeters.coerceIn(10f, 150f))
    }
    var autoSplitSliderMin by remember(settings.autoSplitGapMinutes) {
        mutableFloatStateOf(settings.autoSplitGapMinutes.toFloat().coerceIn(0f, 120f))
    }
    var offRouteSliderM by remember(settings.offRouteAlertMeters) {
        mutableFloatStateOf(settings.offRouteAlertMeters.coerceIn(15f, 150f))
    }

    // Re-read OS permissions / battery exemption / overlay grant whenever returning from Android Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                diagRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(diagRefreshTick) {
        tileCacheBytes = container.mapTileCacheManager.cacheSizeBytes()
    }

    // Universal OOM-safe streaming file importer (GPX, KML, GeoJSON, VektorLog JSON, Google Maps Timeline JSON)
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null || isImporting) return@rememberLauncherForActivityResult
        isImporting = true
        scope.launch {
            try {
                val defaultTrackFallback = context.getString(R.string.imported_track_default_name)
                val displayName = withContext(Dispatchers.IO) {
                    resolveDocumentDisplayName(context, uri)
                        ?: uri.lastPathSegment
                        ?: defaultTrackFallback
                }
                // Detect AES-256-GCM Encrypted Vault archives (.vlvault.json) before streaming standard formats
                var vaultTooLarge = false
                val detectedVaultContent = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val headerBuf = ByteArray(1024)
                            val read = stream.read(headerBuf)
                            if (read > 0 && EncryptedVaultEngine.isEncryptedVault(String(headerBuf, 0, read, Charsets.UTF_8))) {
                                val bounded = context.contentResolver.openInputStream(uri)?.use { vaultStream ->
                                    EncryptedVaultEngine.readBoundedVaultText(vaultStream)
                                }
                                if (bounded == null) {
                                    vaultTooLarge = true
                                }
                                bounded
                            } else {
                                null
                            }
                        }
                    }.getOrNull()
                }
                if (vaultTooLarge) {
                    snackbarHostState.showSnackbar(context.getString(R.string.settings_import_failed))
                    return@launch
                }
                if (detectedVaultContent != null) {
                    pendingVaultJson = detectedVaultContent to displayName
                    vaultImportPass = ""
                    vaultImportError = false
                    return@launch
                }

                val summary = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            trackingRepo.importStream(stream, displayName)
                        }
                    }.getOrNull()
                }
                if (summary == null) {
                    snackbarHostState.showSnackbar(context.getString(R.string.settings_import_failed))
                    return@launch
                }
                val msg = when {
                    summary.tracksCount == 0 && summary.waypointsCount == 0 && summary.placesCount == 0 -> {
                        context.getString(
                            R.string.settings_import_empty_fmt,
                            summary.sourceFormat,
                            summary.warnings.joinToString()
                        )
                    }
                    summary.sourceFormat == "JSON_ERROR" && summary.warnings.isNotEmpty() -> {
                        context.resources.getQuantityString(
                            R.plurals.settings_import_partial_fmt,
                            summary.tracksCount,
                            summary.tracksCount,
                            summary.pointsCount,
                            summary.warnings.joinToString()
                        )
                    }
                    else -> {
                        context.resources.getQuantityString(
                            R.plurals.settings_import_success_fmt,
                            summary.tracksCount,
                            summary.tracksCount,
                            summary.pointsCount,
                            summary.waypointsCount,
                            summary.placesCount,
                            summary.sourceFormat
                        )
                    }
                }
                snackbarHostState.showSnackbar(msg)
            } finally {
                isImporting = false
            }
        }
    }

    val fineGranted = remember(diagRefreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }
    val bgGranted = remember(diagRefreshTick) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        } else true
    }
    val batteryExempt = remember(diagRefreshTick) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }
    val overlayGranted = remember(diagRefreshTick) {
        Settings.canDrawOverlays(context)
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { pad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    text = stringResource(R.string.settings_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = VektorColors.Cyan
                )
            }

            // 1. GPS Engine & Custom Profile Tuning
            item {
                SettingsCard(title = stringResource(R.string.settings_section_tracking)) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TrackingProfile.entries.forEach { prof ->
                            FilterChip(
                                selected = settings.trackingProfile == prof,
                                onClick = { scope.launch { settingsRepo.setTrackingProfile(prof) } },
                                label = { Text(prof.localizedLabel(), fontSize = 11.sp) }
                            )
                        }
                    }
                    Text(
                        text = stringResource(
                            R.string.settings_profile_active_summary,
                            settings.effectiveIntervalMs() / 1000L,
                            settings.effectiveMinDistanceM().toInt(),
                            settings.effectiveMaxAccuracyM().toInt()
                        ),
                        fontSize = 11.sp,
                        color = VektorColors.Emerald
                    )
                    Text(
                        text = stringResource(R.string.settings_custom_interval_fmt, customIntervalSliderSec.toInt()),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = customIntervalSliderSec,
                        onValueChange = { customIntervalSliderSec = it },
                        onValueChangeFinished = {
                            scope.launch {
                                settingsRepo.setCustomTrackingParams(
                                    customIntervalSliderSec.toLong() * 1000L,
                                    customMinDistSliderM,
                                    maxAccSliderM
                                )
                                settingsRepo.setTrackingProfile(TrackingProfile.CUSTOM)
                            }
                        },
                        valueRange = 1f..60f
                    )
                    Text(
                        text = stringResource(R.string.settings_custom_min_dist_fmt, customMinDistSliderM.toInt()),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = customMinDistSliderM,
                        onValueChange = { customMinDistSliderM = it },
                        onValueChangeFinished = {
                            scope.launch {
                                settingsRepo.setCustomTrackingParams(
                                    customIntervalSliderSec.toLong() * 1000L,
                                    customMinDistSliderM,
                                    maxAccSliderM
                                )
                                settingsRepo.setTrackingProfile(TrackingProfile.CUSTOM)
                            }
                        },
                        valueRange = 0f..100f
                    )
                    Text(
                        text = stringResource(R.string.settings_custom_max_acc_fmt, maxAccSliderM.toInt()),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = maxAccSliderM,
                        onValueChange = { maxAccSliderM = it },
                        onValueChangeFinished = {
                            scope.launch {
                                settingsRepo.setCustomTrackingParams(
                                    customIntervalSliderSec.toLong() * 1000L,
                                    customMinDistSliderM,
                                    maxAccSliderM
                                )
                                settingsRepo.setTrackingProfile(TrackingProfile.CUSTOM)
                            }
                        },
                        valueRange = 10f..150f
                    )
                }
            }

            // 2. Signal Filtering & Sensors
            item {
                SettingsCard(title = stringResource(R.string.settings_section_filtering)) {
                    ToggleRow(
                        title = stringResource(R.string.settings_kalman_title),
                        subtitle = stringResource(R.string.settings_kalman_desc),
                        checked = settings.kalmanFilterEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setKalmanFilterEnabled(it) } }
                    )
                    ToggleRow(
                        title = stringResource(R.string.settings_antidrift_title),
                        subtitle = stringResource(R.string.settings_antidrift_desc),
                        checked = settings.antiDriftEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setAntiDriftEnabled(it) } }
                    )
                    ToggleRow(
                        title = stringResource(R.string.settings_baro_title),
                        subtitle = stringResource(R.string.settings_baro_desc),
                        checked = settings.barometerFusionEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setBarometerFusionEnabled(it) } }
                    )
                }
            }

            // 3. Auto-Pause, Auto-Split & Battery Guard
            item {
                SettingsCard(title = stringResource(R.string.settings_section_automation)) {
                    ToggleRow(
                        title = stringResource(R.string.settings_autopause_title),
                        subtitle = stringResource(R.string.settings_autopause_desc, settings.autoPauseDelaySec),
                        checked = settings.autoPauseEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setAutoPause(it) } }
                    )
                    ToggleRow(
                        title = stringResource(R.string.settings_lowbatt_title),
                        subtitle = stringResource(
                            R.string.settings_lowbatt_desc,
                            settings.lowBatterySaverPct,
                            settings.lowBatteryStopPct
                        ),
                        checked = settings.lowBatteryGuardEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setLowBatteryGuard(it) } }
                    )
                    ToggleRow(
                        title = stringResource(R.string.settings_geofence_title),
                        subtitle = stringResource(R.string.settings_geofence_desc),
                        checked = settings.geofenceAlertsEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setGeofenceAlertsEnabled(it) } }
                    )
                    ToggleRow(
                        title = stringResource(R.string.settings_autoresume_title),
                        subtitle = stringResource(R.string.settings_autoresume_desc),
                        checked = settings.autoResumeAfterBoot,
                        onCheckedChange = { scope.launch { settingsRepo.setAutoResumeAfterBoot(it) } }
                    )
                    Text(
                        text = if (autoSplitSliderMin.toInt() == 0) {
                            stringResource(R.string.settings_autosplit_off)
                        } else {
                            stringResource(R.string.settings_autosplit_min, autoSplitSliderMin.toInt())
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = autoSplitSliderMin,
                        onValueChange = { autoSplitSliderMin = it },
                        onValueChangeFinished = {
                            scope.launch { settingsRepo.setAutoSplitGapMinutes(autoSplitSliderMin.toInt()) }
                        },
                        valueRange = 0f..120f
                    )
                }
            }

            // 3b. Voice Audio Split Cues (TTS) & Ghost Off-Route Deviation Guard
            item {
                SettingsCard(title = stringResource(R.string.settings_section_coaching)) {
                    ToggleRow(
                        title = stringResource(R.string.settings_audio_cues_title),
                        subtitle = stringResource(R.string.settings_audio_cues_desc, settings.audioSplitIntervalMeters),
                        checked = settings.audioSplitCuesEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setAudioSplitCues(it) } }
                    )
                    Text(
                        text = stringResource(R.string.settings_audio_interval_label),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(500 to "500m", 1_000 to "1 km", 2_000 to "2 km", 5_000 to "5 km").forEach { (meters, lbl) ->
                            FilterChip(
                                selected = settings.audioSplitIntervalMeters == meters,
                                onClick = {
                                    scope.launch {
                                        settingsRepo.setAudioSplitCues(settings.audioSplitCuesEnabled, meters)
                                    }
                                },
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }
                    ToggleRow(
                        title = stringResource(R.string.settings_offroute_title),
                        subtitle = stringResource(R.string.settings_offroute_desc, offRouteSliderM.toInt()),
                        checked = settings.offRouteAlertEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setOffRouteAlert(it) } }
                    )
                    Text(
                        text = stringResource(R.string.settings_offroute_radius_fmt, offRouteSliderM.toInt()),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = offRouteSliderM,
                        onValueChange = { offRouteSliderM = it },
                        onValueChangeFinished = {
                            scope.launch {
                                settingsRepo.setOffRouteAlert(settings.offRouteAlertEnabled, offRouteSliderM)
                            }
                        },
                        valueRange = 15f..150f
                    )
                }
            }

            // 4. Map, Privacy & Floating HUD
            item {
                SettingsCard(title = stringResource(R.string.settings_section_map_privacy)) {
                    ToggleRow(
                        title = stringResource(R.string.settings_privacy_export_title),
                        subtitle = stringResource(R.string.settings_privacy_export_desc),
                        checked = settings.privacyRedactionOnExport,
                        onCheckedChange = { scope.launch { settingsRepo.setPrivacyRedactionOnExport(it) } }
                    )
                    ToggleRow(
                        title = stringResource(R.string.settings_online_tiles_title),
                        subtitle = stringResource(R.string.settings_online_tiles_desc, tileCacheBytes / 1024),
                        checked = settings.onlineTilesAllowed,
                        onCheckedChange = { scope.launch { settingsRepo.setOnlineTilesAllowed(it) } }
                    )
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val freed = container.mapTileCacheManager.clearCache()
                                tileCacheBytes = 0L
                                snackbarHostState.showSnackbar(
                                    context.getString(R.string.settings_tiles_cleared_snackbar, freed / 1024)
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_clear_tiles))
                    }
                    ToggleRow(
                        title = stringResource(R.string.settings_hud_title),
                        subtitle = if (overlayGranted) {
                            stringResource(R.string.settings_hud_desc_granted)
                        } else {
                            stringResource(R.string.settings_hud_desc_grant)
                        },
                        checked = settings.floatingHudEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && !overlayGranted) {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    "package:${context.packageName}".toUri()
                                )
                                runCatching { context.startActivity(intent) }
                            } else {
                                scope.launch { settingsRepo.setFloatingHud(enabled) }
                            }
                        }
                    )
                    if (settings.floatingHudEnabled) {
                        ToggleRow(
                            title = stringResource(R.string.settings_hud_clickthrough_title),
                            subtitle = stringResource(R.string.settings_hud_clickthrough_desc),
                            checked = settings.floatingHudClickThrough,
                            onCheckedChange = { scope.launch { settingsRepo.setFloatingHud(true, it) } }
                        )
                    }
                }
            }

            // 5. Appearance, Units, Coordinates & Bilingual EN/LV Language
            item {
                SettingsCard(title = stringResource(R.string.settings_section_appearance)) {
                    Text(stringResource(R.string.settings_theme_label), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AppThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { scope.launch { settingsRepo.setThemeMode(mode) } },
                                label = { Text(stringResource(mode.labelRes()), fontSize = 11.sp) }
                            )
                        }
                    }

                    Text(stringResource(R.string.settings_units_label), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        UnitSystem.entries.forEach { u ->
                            FilterChip(
                                selected = settings.unitSystem == u,
                                onClick = { scope.launch { settingsRepo.setUnitSystem(u) } },
                                label = { Text(stringResource(u.labelRes()), fontSize = 11.sp) }
                            )
                        }
                    }

                    Text(stringResource(R.string.settings_coord_format_label), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CoordinateFormat.entries.forEach { fmt ->
                            FilterChip(
                                selected = settings.coordinateFormat == fmt,
                                onClick = { scope.launch { settingsRepo.setCoordinateFormat(fmt) } },
                                label = { Text(stringResource(fmt.labelRes()), fontSize = 11.sp) }
                            )
                        }
                    }

                    ToggleRow(
                        title = stringResource(R.string.settings_keep_screen_on),
                        subtitle = stringResource(R.string.settings_keep_screen_on_desc),
                        checked = settings.keepScreenOnLive,
                        onCheckedChange = { scope.launch { settingsRepo.setKeepScreenOnLive(it) } }
                    )
                    Text(stringResource(R.string.settings_language_label), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            AppLanguage.SYSTEM to stringResource(R.string.theme_system),
                            AppLanguage.ENGLISH to "English",
                            AppLanguage.LATVIAN to "Latviešu"
                        ).forEach { (lang, label) ->
                            FilterChip(
                                selected = currentLanguage == lang,
                                onClick = {
                                    currentLanguage = lang
                                    val appCtx = context.applicationContext
                                    AppLocaleManager.setLanguage(context, lang)
                                    VektorLogTileService.requestTileSync(appCtx)
                                    AppShortcutsManager.refreshShortcuts(appCtx)
                                    LocationTrackerService.refreshLocale(appCtx)
                                    container.applicationScope.launch {
                                        VektorLogGlanceWidget.updateAll(appCtx)
                                    }
                                },
                                label = { Text(label, fontSize = 11.sp) }
                            )
                        }
                    }
                }
            }

            // 5b. Security, App Lock & Advanced Privacy Obfuscation (v3.0)
            item {
                SettingsCard(title = stringResource(R.string.settings_section_security)) {
                    ToggleRow(
                        title = stringResource(R.string.settings_spoof_sentinel_title),
                        subtitle = stringResource(R.string.settings_spoof_sentinel_desc),
                        checked = settings.spoofingSentinelEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setSpoofingSentinelEnabled(it) } }
                    )
                    ToggleRow(
                        title = stringResource(R.string.settings_screen_secure_title),
                        subtitle = stringResource(R.string.settings_screen_secure_desc),
                        checked = settings.screenSecurityEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setScreenSecurityEnabled(it) } }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                newPinInput = ""
                                confirmPinInput = ""
                                pinError = false
                                showPinDialog = true
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                if (settings.appLockEnabled && settings.appLockPinHash.isNotBlank()) {
                                    stringResource(R.string.settings_pin_change_btn)
                                } else {
                                    stringResource(R.string.settings_pin_setup_btn)
                                },
                                fontSize = 11.sp
                            )
                        }
                        if (settings.appLockEnabled && settings.appLockPinHash.isNotBlank()) {
                            OutlinedButton(
                                onClick = onRequestImmediateLock,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.action_lock_now), fontSize = 11.sp)
                            }
                        }
                    }
                    if (settings.appLockEnabled && settings.appLockPinHash.isNotBlank()) {
                        Text(
                            text = stringResource(R.string.settings_pin_timeout_label),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                0 to stringResource(R.string.settings_timeout_immediate),
                                60 to "1m",
                                300 to "5m"
                            ).forEach { (sec, lbl) ->
                                FilterChip(
                                    selected = settings.appLockTimeoutSec == sec,
                                    onClick = { scope.launch { settingsRepo.setAppPinLock(true, timeoutSec = sec) } },
                                    label = { Text(lbl, fontSize = 11.sp) }
                                )
                            }
                            FilterChip(
                                selected = false,
                                onClick = {
                                    scope.launch {
                                        settingsRepo.setAppPinLock(enabled = false, pinHash = "")
                                        snackbarHostState.showSnackbar(context.getString(R.string.settings_pin_disabled_snackbar))
                                    }
                                },
                                label = { Text(stringResource(R.string.settings_pin_disable_btn), fontSize = 11.sp, color = VektorColors.Coral) }
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.settings_endpoint_trim_label),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0f to stringResource(R.string.option_off), 200f to "200m", 500f to "500m", 1000f to "1 km").forEach { (m, lbl) ->
                            FilterChip(
                                selected = settings.exportEndpointTrimMeters == m,
                                onClick = { scope.launch { settingsRepo.setExportObfuscation(endpointTrimMeters = m) } },
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.settings_geo_indist_label),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0f to stringResource(R.string.option_off), 25f to "±25m", 50f to "±50m", 150f to "±150m").forEach { (m, lbl) ->
                            FilterChip(
                                selected = settings.exportGeoIndistinguishabilityMeters == m,
                                onClick = { scope.launch { settingsRepo.setExportObfuscation(geoIndistMeters = m) } },
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }

                    ToggleRow(
                        title = stringResource(R.string.settings_strip_ts_title),
                        subtitle = stringResource(R.string.settings_strip_ts_desc),
                        checked = settings.exportStripTimestamps,
                        onCheckedChange = { scope.launch { settingsRepo.setExportObfuscation(stripTimestamps = it) } }
                    )
                }
            }

            // 5c. Backcountry Safety: Crash Detection, Dead-Man Switch & SOS Contact + Athlete Profile
            item {
                SettingsCard(title = stringResource(R.string.settings_section_safety)) {
                    ToggleRow(
                        title = stringResource(R.string.settings_crash_detect_title),
                        subtitle = stringResource(R.string.settings_crash_detect_desc),
                        checked = settings.crashDetectionEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setCrashDetection(it) } }
                    )
                    if (settings.crashDetectionEnabled) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CrashSensitivity.entries.forEach { sens ->
                                FilterChip(
                                    selected = settings.crashSensitivity == sens,
                                    onClick = { scope.launch { settingsRepo.setCrashDetection(true, sens) } },
                                    label = { Text(stringResource(sens.labelRes()), fontSize = 11.sp) }
                                )
                            }
                        }
                    }

                    Text(
                        text = stringResource(R.string.settings_deadman_label),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0 to stringResource(R.string.option_off), 15 to "15m", 30 to "30m", 60 to "60m", 120 to "120m").forEach { (mins, lbl) ->
                            FilterChip(
                                selected = settings.deadManSwitchMinutes == mins,
                                onClick = { scope.launch { settingsRepo.setDeadManSwitchMinutes(mins) } },
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            contactNameInput = settings.emergencyContactName
                            contactPhoneInput = settings.emergencyContactPhone
                            showContactDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (settings.emergencyContactPhone.isNotBlank()) {
                                stringResource(
                                    R.string.settings_sos_contact_set_fmt,
                                    settings.emergencyContactName.ifBlank { settings.emergencyContactPhone },
                                    settings.emergencyContactPhone
                                )
                            } else {
                                stringResource(R.string.settings_sos_contact_add_btn)
                            },
                            fontSize = 12.sp
                        )
                    }

                    Text(
                        text = stringResource(R.string.settings_user_weight_fmt, weightSliderKg.toInt()),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = weightSliderKg,
                        onValueChange = { weightSliderKg = it },
                        onValueChangeFinished = {
                            scope.launch { settingsRepo.setUserWeightKg(weightSliderKg) }
                        },
                        valueRange = 40f..140f
                    )
                }
            }

            // 6. Universal Import (GPX / KML / GeoJSON / VektorLog JSON / Encrypted Vault / Google Maps Timeline) & Backup
            item {
                SettingsCard(title = stringResource(R.string.settings_section_data)) {
                    Text(
                        text = stringResource(R.string.settings_retention_title),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            0 to stringResource(R.string.settings_retention_forever),
                            30 to stringResource(R.string.days_short_fmt, 30),
                            90 to stringResource(R.string.days_short_fmt, 90),
                            365 to stringResource(R.string.days_short_fmt, 365)
                        ).forEach { (days, label) ->
                            FilterChip(
                                selected = settings.retentionDays == days,
                                onClick = { scope.launch { settingsRepo.setRetentionDays(days) } },
                                label = { Text(label, fontSize = 11.sp) }
                            )
                        }
                    }
                    Button(
                        onClick = { importLauncher.launch(arrayOf("*/*")) },
                        enabled = !isImporting,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (isImporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.settings_importing))
                        } else {
                            Text(stringResource(R.string.settings_import_file_v2))
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            vaultExportPass = ""
                            vaultExportConfirm = ""
                            vaultExportError = false
                            showExportVaultDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_export_encrypted_vault))
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val payload = withContext(Dispatchers.IO) { trackingRepo.exportFullBackup() }
                                val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                                val outFile = File(dir, payload.fileName)
                                withContext(Dispatchers.IO) { outFile.writeText(payload.content) }
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = payload.mimeType
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, payload.fileName))
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_export_backup))
                    }

                    // Storage Health & Duplicate Track Cleaner
                    Text(
                        text = pluralStringResource(
                            R.plurals.settings_storage_health_fmt,
                            storageHealth.totalTracks,
                            storageHealth.totalTracks,
                            storageHealth.totalPoints,
                            storageHealth.estimatedDbBytes / 1024L,
                            storageHealth.healthScore
                        ),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (storageHealth.emptyOrCorruptTrackIds.isNotEmpty() || storageHealth.duplicateTrackIds.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (storageHealth.emptyOrCorruptTrackIds.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            val removed = withContext(Dispatchers.IO) { trackingRepo.cleanEmptyTracks() }
                                            snackbarHostState.showSnackbar(
                                                context.resources.getQuantityString(R.plurals.settings_cleaned_empty_fmt, removed, removed)
                                            )
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        stringResource(R.string.settings_clean_empty_btn, storageHealth.emptyOrCorruptTrackIds.size),
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            if (storageHealth.duplicateTrackIds.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            val removed = withContext(Dispatchers.IO) { trackingRepo.removeDuplicateTracks() }
                                            snackbarHostState.showSnackbar(
                                                context.resources.getQuantityString(R.plurals.settings_cleaned_dups_fmt, removed, removed)
                                            )
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        stringResource(R.string.settings_clean_dups_btn, storageHealth.duplicateTrackIds.size),
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 7. Background Survival & Permissions Diagnostics
            item {
                SettingsCard(title = stringResource(R.string.settings_section_diagnostics)) {
                    DiagnosticRow(stringResource(R.string.diag_precise_gps), fineGranted)
                    DiagnosticRow(stringResource(R.string.diag_background_loc), bgGranted)
                    DiagnosticRow(stringResource(R.string.diag_battery_unrestricted), batteryExempt)
                    DiagnosticRow(stringResource(R.string.diag_overlay_perm), overlayGranted)
                    Spacer(Modifier.height(4.dp))
                    if (!batteryExempt) {
                        OutlinedButton(
                            onClick = {
                                val batterySettings = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = "package:${context.packageName}".toUri()
                                }
                                runCatching { context.startActivity(batterySettings) }
                                    .onFailure { runCatching { context.startActivity(appDetails) } }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.settings_battery_unrestricted))
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = "package:${context.packageName}".toUri()
                            }
                            runCatching { context.startActivity(intent) }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_open_app_settings))
                    }
                    OutlinedButton(
                        onClick = {
                            val hubIntent = Intent("com.loghub.suite.ACTION_CHECK_UPDATES").apply {
                                putExtra("extra_package_id", context.packageName)
                                putExtra("extra_auto_check", true)
                            }
                            val launched = runCatching {
                                if (hubIntent.resolveActivity(context.packageManager) != null) {
                                    context.startActivity(hubIntent)
                                    true
                                } else {
                                    false
                                }
                            }.getOrDefault(false)
                            if (!launched) {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, "https://github.com/viktors1982/LogHub/releases".toUri())
                                    )
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_check_updates_loghub))
                    }
                }
            }
        }
    }

    // PIN Vault Setup Dialog
    if (showPinDialog) {
        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            title = { Text(stringResource(R.string.settings_pin_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.settings_pin_dialog_desc), fontSize = 12.sp)
                    OutlinedTextField(
                        value = newPinInput,
                        onValueChange = {
                            if (it.length <= 8 && it.all(Char::isDigit)) {
                                newPinInput = it
                                pinError = false
                            }
                        },
                        label = { Text(stringResource(R.string.settings_pin_new_hint)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = confirmPinInput,
                        onValueChange = {
                            if (it.length <= 8 && it.all(Char::isDigit)) {
                                confirmPinInput = it
                                pinError = false
                            }
                        },
                        label = { Text(stringResource(R.string.settings_pin_confirm_hint)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true,
                        isError = pinError,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (pinError) {
                        Text(stringResource(R.string.settings_pin_mismatch), color = VektorColors.Coral, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!AppSecurityLockEngine.isValidPinFormat(newPinInput) || newPinInput != confirmPinInput) {
                        pinError = true
                        return@TextButton
                    }
                    val pinToHash = newPinInput
                    showPinDialog = false
                    scope.launch {
                        val hash = withContext(Dispatchers.Default) { AppSecurityLockEngine.hashPin(pinToHash) }
                        settingsRepo.setAppPinLock(enabled = true, pinHash = hash)
                        snackbarHostState.showSnackbar(context.getString(R.string.settings_pin_enabled_snackbar))
                    }
                }) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showPinDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Export AES-256-GCM Encrypted Vault Dialog
    if (showExportVaultDialog) {
        val strength = remember(vaultExportPass) { EncryptedVaultEngine.evaluatePassphraseStrength(vaultExportPass) }
        val strengthColor = when (strength) {
            PassphraseStrength.STRONG -> VektorColors.Emerald
            PassphraseStrength.FAIR -> VektorColors.Amber
            PassphraseStrength.WEAK -> VektorColors.Coral
        }
        AlertDialog(
            onDismissRequest = { showExportVaultDialog = false },
            title = { Text(stringResource(R.string.vault_export_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.vault_export_dialog_desc), fontSize = 12.sp)
                    OutlinedTextField(
                        value = vaultExportPass,
                        onValueChange = {
                            vaultExportPass = it
                            vaultExportError = false
                        },
                        label = { Text(stringResource(R.string.vault_passphrase_hint)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (vaultExportPass.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.vault_strength_fmt, stringResource(strength.labelRes())),
                            fontSize = 11.sp,
                            color = strengthColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    OutlinedTextField(
                        value = vaultExportConfirm,
                        onValueChange = {
                            vaultExportConfirm = it
                            vaultExportError = false
                        },
                        label = { Text(stringResource(R.string.vault_passphrase_confirm_hint)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        isError = vaultExportError,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (vaultExportError) {
                        Text(stringResource(R.string.vault_passphrase_error), color = VektorColors.Coral, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isVaultBusy,
                    onClick = {
                        if (isVaultBusy) return@TextButton
                        if (vaultExportPass.length < 6 || vaultExportPass != vaultExportConfirm) {
                            vaultExportError = true
                            return@TextButton
                        }
                        val chars = vaultExportPass.toCharArray()
                        vaultExportPass = ""
                        vaultExportConfirm = ""
                        showExportVaultDialog = false
                        isVaultBusy = true
                        scope.launch {
                            try {
                                val payload = withContext(Dispatchers.IO) { trackingRepo.exportEncryptedVault(chars) }
                                val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                                val outFile = File(dir, payload.fileName)
                                withContext(Dispatchers.IO) { outFile.writeText(payload.content) }
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = payload.mimeType
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, payload.fileName))
                            } finally {
                                chars.fill('\u0000')
                                isVaultBusy = false
                            }
                        }
                    }
                ) {
                    Text(stringResource(R.string.vault_encrypt_export_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportVaultDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Decrypt & Import AES-256-GCM Encrypted Vault Dialog
    pendingVaultJson?.let { (vaultRaw, fileName) ->
        AlertDialog(
            onDismissRequest = { pendingVaultJson = null },
            title = { Text(stringResource(R.string.vault_import_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.vault_import_dialog_desc, fileName), fontSize = 12.sp)
                    OutlinedTextField(
                        value = vaultImportPass,
                        onValueChange = {
                            vaultImportPass = it
                            vaultImportError = false
                        },
                        label = { Text(stringResource(R.string.vault_passphrase_hint)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        isError = vaultImportError,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (vaultImportError) {
                        Text(stringResource(R.string.vault_decrypt_failed), color = VektorColors.Coral, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isVaultBusy,
                    onClick = {
                        if (isVaultBusy) return@TextButton
                        if (vaultImportPass.isEmpty()) {
                            vaultImportError = true
                            return@TextButton
                        }
                        val chars = vaultImportPass.toCharArray()
                        isVaultBusy = true
                        scope.launch {
                            try {
                                val (decResult, impResult) = withContext(Dispatchers.IO) {
                                    trackingRepo.importEncryptedVault(vaultRaw, chars, fileName)
                                }
                                if (decResult is VaultDecryptResult.Success && impResult != null) {
                                    vaultImportPass = ""
                                    pendingVaultJson = null
                                    val ptsTotal = impResult.tracks.sumOf { it.points.size }
                                    snackbarHostState.showSnackbar(
                                        context.resources.getQuantityString(
                                            R.plurals.settings_import_success_fmt,
                                            impResult.tracks.size,
                                            impResult.tracks.size,
                                            ptsTotal,
                                            impResult.waypoints.size,
                                            impResult.places.size,
                                            "AES-256-GCM VAULT"
                                        )
                                    )
                                } else {
                                    vaultImportError = true
                                }
                            } finally {
                                chars.fill('\u0000')
                                isVaultBusy = false
                            }
                        }
                    }
                ) {
                    if (isVaultBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.vault_decrypt_import_btn))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isVaultBusy,
                    onClick = {
                        vaultImportPass = ""
                        pendingVaultJson = null
                    }
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Emergency Contact Dialog
    if (showContactDialog) {
        AlertDialog(
            onDismissRequest = { showContactDialog = false },
            title = { Text(stringResource(R.string.settings_sos_contact_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = contactNameInput,
                        onValueChange = { contactNameInput = it },
                        label = { Text(stringResource(R.string.settings_sos_contact_name_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = contactPhoneInput,
                        onValueChange = { contactPhoneInput = it },
                        label = { Text(stringResource(R.string.settings_sos_contact_phone_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = contactNameInput
                    val p = contactPhoneInput
                    showContactDialog = false
                    scope.launch { settingsRepo.setEmergencyContact(n, p) }
                }) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showContactDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontWeight = FontWeight.Bold, color = VektorColors.Cyan)
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun DiagnosticRow(label: String, ok: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 13.sp)
        Text(
            text = if (ok) stringResource(R.string.diag_status_ok) else stringResource(R.string.diag_status_action),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = if (ok) VektorColors.Emerald else VektorColors.Amber
        )
    }
}

private fun resolveDocumentDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()
}
