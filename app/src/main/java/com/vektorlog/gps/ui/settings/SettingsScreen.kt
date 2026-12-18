package com.vektorlog.gps.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogContainer
import com.vektorlog.gps.data.model.AppThemeMode
import com.vektorlog.gps.data.model.CoordinateFormat
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.ui.theme.VektorColors
import com.vektorlog.gps.util.AppLanguage
import com.vektorlog.gps.util.AppLocaleManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SettingsScreen(
    container: VektorLogContainer,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val settingsRepo = container.settingsRepository
    val trackingRepo = container.trackingRepository
    val settings by settingsRepo.settingsFlow.collectAsStateWithLifecycle(VektorLogSettings())

    var currentLanguage by remember { mutableStateOf(AppLocaleManager.getCurrentLanguage(context)) }
    var tileCacheBytes by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        tileCacheBytes = container.mapTileCacheManager.cacheSizeBytes()
    }

    // Universal file importer (GPX, KML, GeoJSON, VektorLog JSON, Google Maps Timeline JSON)
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val content = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (content.isNullOrBlank()) {
                snackbarHostState.showSnackbar("Failed to read selected file")
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                trackingRepo.importContent(content, uri.lastPathSegment ?: "Imported Track")
            }
            val msg = if (result.tracks.isEmpty() && result.waypoints.isEmpty()) {
                "Import (${result.sourceFormat}): ${result.warnings.joinToString()}"
            } else {
                "Imported ${result.tracks.size} tracks, ${result.waypoints.size} pins, ${result.places.size} places (${result.sourceFormat})"
            }
            snackbarHostState.showSnackbar(msg)
        }
    }

    val fineGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val bgGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    } else true
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val batteryExempt = pm.isIgnoringBatteryOptimizations(context.packageName)
    val overlayGranted = Settings.canDrawOverlays(context)

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) }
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

            // 1. Signal Filtering & Sensors
            item {
                SettingsCard(title = stringResource(R.string.settings_section_filtering)) {
                    ToggleRow(
                        title = "2D Kalman Coordinate Smoothing",
                        subtitle = "Smooths multipath noise while preserving sharp corners",
                        checked = settings.kalmanFilterEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setKalmanFilterEnabled(it) } }
                    )
                    ToggleRow(
                        title = "Anti-Drift Stationary Lock",
                        subtitle = "Eliminates indoor GPS spiderwebs when stopped",
                        checked = settings.antiDriftEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setAntiDriftEnabled(it) } }
                    )
                    ToggleRow(
                        title = "Barometer Altitude Fusion",
                        subtitle = "GPS-calibrated hardware pressure sensor for accurate climb/grade",
                        checked = settings.barometerFusionEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setBarometerFusionEnabled(it) } }
                    )
                    Text(
                        text = "Max Accuracy Gate: ${settings.maxAccuracyMeters.toInt()} m",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = settings.maxAccuracyMeters,
                        onValueChange = {
                            scope.launch {
                                settingsRepo.setCustomTrackingParams(
                                    settings.customIntervalMs,
                                    settings.customMinDistanceM,
                                    it
                                )
                            }
                        },
                        valueRange = 10f..150f
                    )
                }
            }

            // 2. Auto-Pause, Auto-Split & Battery Guard
            item {
                SettingsCard(title = stringResource(R.string.settings_section_automation)) {
                    ToggleRow(
                        title = "Smart Auto-Pause",
                        subtitle = "Throttle GPS when stationary > ${settings.autoPauseDelaySec}s",
                        checked = settings.autoPauseEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setAutoPause(it) } }
                    )
                    ToggleRow(
                        title = "Low-Battery Protection Guard",
                        subtitle = "Battery Saver at ${settings.lowBatterySaverPct}%, safe stop at ${settings.lowBatteryStopPct}%",
                        checked = settings.lowBatteryGuardEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setLowBatteryGuard(it) } }
                    )
                    ToggleRow(
                        title = "Geofence Arrival/Departure Alerts",
                        subtitle = "Notify on entering/leaving Saved Places",
                        checked = settings.geofenceAlertsEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setGeofenceAlertsEnabled(it) } }
                    )
                    ToggleRow(
                        title = "Auto-Resume After Reboot",
                        subtitle = "Resume interrupted tracks cleanly on app launch",
                        checked = settings.autoResumeAfterBoot,
                        onCheckedChange = { scope.launch { settingsRepo.setAutoResumeAfterBoot(it) } }
                    )
                    Text(
                        text = "Auto-Split Idle Gap: ${if (settings.autoSplitGapMinutes == 0) "Off" else "${settings.autoSplitGapMinutes} min"}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = settings.autoSplitGapMinutes.toFloat(),
                        onValueChange = { scope.launch { settingsRepo.setAutoSplitGapMinutes(it.toInt()) } },
                        valueRange = 0f..120f
                    )
                }
            }

            // 3. Map, Privacy & Floating HUD
            item {
                SettingsCard(title = stringResource(R.string.settings_section_map_privacy)) {
                    ToggleRow(
                        title = "Privacy Zone Redaction on Export",
                        subtitle = "Strip coordinates inside Privacy Zones in GPX/KML/GeoJSON/Cards",
                        checked = settings.privacyRedactionOnExport,
                        onCheckedChange = { scope.launch { settingsRepo.setPrivacyRedactionOnExport(it) } }
                    )
                    ToggleRow(
                        title = "Online Map Tiles (OSM / Dark / Topo)",
                        subtitle = "Opt-in only; cached locally for offline reuse (${tileCacheBytes / 1024} KB cached)",
                        checked = settings.onlineTilesAllowed,
                        onCheckedChange = { scope.launch { settingsRepo.setOnlineTilesAllowed(it) } }
                    )
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val freed = container.mapTileCacheManager.clearCache()
                                tileCacheBytes = 0L
                                snackbarHostState.showSnackbar("Cleared ${freed / 1024} KB of cached map tiles")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_clear_tiles))
                    }
                    ToggleRow(
                        title = "Floating Telemetry HUD Overlay",
                        subtitle = if (overlayGranted) "Compact pill over maps/camera" else "Tap to grant Display Over Other Apps",
                        checked = settings.floatingHudEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && !overlayGranted) {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                                context.startActivity(intent)
                            } else {
                                scope.launch { settingsRepo.setFloatingHud(enabled) }
                            }
                        }
                    )
                    if (settings.floatingHudEnabled) {
                        ToggleRow(
                            title = "Click-Through HUD (Non-Touchable)",
                            subtitle = "Touches pass through HUD directly to apps underneath",
                            checked = settings.floatingHudClickThrough,
                            onCheckedChange = { scope.launch { settingsRepo.setFloatingHud(true, it) } }
                        )
                    }
                }
            }

            // 4. Appearance, Units, Coordinates & Bilingual EN/LV Language
            item {
                SettingsCard(title = stringResource(R.string.settings_section_appearance)) {
                    Text("Theme", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AppThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { scope.launch { settingsRepo.setThemeMode(mode) } },
                                label = { Text(mode.name.replace('_', ' '), fontSize = 11.sp) }
                            )
                        }
                    }

                    Text("Units", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        UnitSystem.entries.forEach { u ->
                            FilterChip(
                                selected = settings.unitSystem == u,
                                onClick = { scope.launch { settingsRepo.setUnitSystem(u) } },
                                label = { Text(u.name, fontSize = 11.sp) }
                            )
                        }
                    }

                    Text("Coordinate Format", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CoordinateFormat.entries.forEach { fmt ->
                            FilterChip(
                                selected = settings.coordinateFormat == fmt,
                                onClick = { scope.launch { settingsRepo.setCoordinateFormat(fmt) } },
                                label = { Text(fmt.name.replace('_', ' '), fontSize = 11.sp) }
                            )
                        }
                    }

                    Text("Language / Valoda", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            AppLanguage.SYSTEM to "System",
                            AppLanguage.ENGLISH to "English",
                            AppLanguage.LATVIAN to "Latviešu"
                        ).forEach { (lang, label) ->
                            FilterChip(
                                selected = currentLanguage == lang,
                                onClick = {
                                    currentLanguage = lang
                                    AppLocaleManager.setLanguage(context, lang)
                                },
                                label = { Text(label, fontSize = 11.sp) }
                            )
                        }
                    }
                }
            }

            // 5. Universal Import (GPX / KML / GeoJSON / VektorLog JSON / Google Maps Timeline) & Backup
            item {
                SettingsCard(title = stringResource(R.string.settings_section_data)) {
                    Button(
                        onClick = { importLauncher.launch(arrayOf("*/*")) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_import_file))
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
                }
            }

            // 6. Background Survival & Permissions Diagnostics
            item {
                SettingsCard(title = stringResource(R.string.settings_section_diagnostics)) {
                    DiagnosticRow("Precise GPS Location", fineGranted)
                    DiagnosticRow("Background Location (All the time)", bgGranted)
                    DiagnosticRow("Unrestricted Battery (Doze Exempt)", batteryExempt)
                    DiagnosticRow("Floating HUD Overlay Permission", overlayGranted)
                    Spacer(Modifier.height(4.dp))
                    if (!batteryExempt) {
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                    data = Uri.parse("package:${context.packageName}")
                                }
                                runCatching { context.startActivity(intent) }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.settings_battery_unrestricted))
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            context.startActivity(intent)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open Android App Settings")
                    }
                }
            }
        }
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
            text = if (ok) "OK" else "ACTION NEEDED",
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = if (ok) VektorColors.Emerald else VektorColors.Amber
        )
    }
}
