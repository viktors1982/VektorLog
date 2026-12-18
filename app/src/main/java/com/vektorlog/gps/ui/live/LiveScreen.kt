package com.vektorlog.gps.ui.live

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.LocalParking
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogContainer
import com.vektorlog.gps.data.model.TrackingProfile
import com.vektorlog.gps.data.model.TrackingState
import com.vektorlog.gps.data.model.WaypointCategory
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.domain.BacktrackCalculator
import com.vektorlog.gps.domain.BatteryEfficiencyEngine
import com.vektorlog.gps.domain.BiomechanicsAnalyticsEngine
import com.vektorlog.gps.domain.GeoMath
import com.vektorlog.gps.domain.GeoPoint
import com.vektorlog.gps.domain.SolarCalculator
import com.vektorlog.gps.service.LocationTrackerService
import com.vektorlog.gps.ui.components.GnssSkyplotView
import com.vektorlog.gps.ui.components.MapViewportState
import com.vektorlog.gps.ui.components.VektorMapCanvas
import com.vektorlog.gps.ui.labelRes
import com.vektorlog.gps.ui.localizedLabel
import com.vektorlog.gps.ui.theme.VektorColors
import com.vektorlog.gps.util.FormatUtils
import kotlinx.coroutines.launch

@Composable
fun LiveScreen(
    container: VektorLogContainer,
    onOpenFullMap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val repo = container.trackingRepository

    val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(VektorLogSettings())
    val trackingState by repo.trackingState.collectAsStateWithLifecycle()
    val telemetry by repo.liveTelemetry.collectAsStateWithLifecycle()
    val gnss by repo.gnssSnapshot.collectAsStateWithLifecycle()
    val baro by repo.barometerSnapshot.collectAsStateWithLifecycle()
    val activePoints by repo.activeTrackPoints.collectAsStateWithLifecycle()
    val ghostTrack by repo.ghostTrack.collectAsStateWithLifecycle()
    val ghostPoints by repo.ghostTrackPoints.collectAsStateWithLifecycle()
    val ghostStatus by repo.ghostRouteStatus.collectAsStateWithLifecycle()
    val latestParking by repo.latestParkingWaypointFlow.collectAsStateWithLifecycle(initialValue = null)
    val savedPlaces by repo.allPlacesFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    var hasLocationPerm by remember {
        mutableStateOf(LocationTrackerService.hasLocationPermission(context))
    }

    val fallbackSolarLoc = remember(hasLocationPerm) {
        if (hasLocationPerm) LocationTrackerService.getBestLastKnownLocation(context) else null
    }
    val solarLat = when {
        telemetry.hasFix -> telemetry.latitude
        fallbackSolarLoc != null -> fallbackSolarLoc.latitude
        else -> 56.9496
    }
    val solarLon = when {
        telemetry.hasFix -> telemetry.longitude
        fallbackSolarLoc != null -> fallbackSolarLoc.longitude
        else -> 24.1052
    }
    val solarInfo = remember(
        (solarLat * 10).toInt(),
        (solarLon * 10).toInt(),
        telemetry.timestampMs / 60_000L
    ) {
        SolarCalculator.compute(solarLat, solarLon)
    }

    val batteryForecast = remember(
        telemetry.batteryStartPct,
        telemetry.batteryPercent,
        telemetry.totalDurationMs / 30_000L,
        settings.trackingProfile,
        settings.lowBatteryStopPct
    ) {
        BatteryEfficiencyEngine.forecastLive(
            batteryStartPct = telemetry.batteryStartPct,
            batteryCurrentPct = telemetry.batteryPercent,
            elapsedMs = telemetry.totalDurationMs,
            profileName = settings.trackingProfile.name,
            stopThresholdPct = settings.lowBatteryStopPct
        )
    }

    // Wire Settings -> Keep Screen On while viewing Live Telemetry cockpit
    DisposableEffect(view, settings.keepScreenOnLive) {
        view.keepScreenOn = settings.keepScreenOnLive
        onDispose { view.keepScreenOn = false }
    }

    // Re-check location permission when returning from Android System Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasLocationPerm = LocationTrackerService.hasLocationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        hasLocationPerm = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
    }

    var showWaypointDialog by remember { mutableStateOf(false) }
    var waypointTitle by remember { mutableStateOf("") }
    var waypointNote by remember { mutableStateOf("") }
    var waypointCategory by remember { mutableStateOf(WaypointCategory.POI) }

    var miniViewport by remember { mutableStateOf(MapViewportState(zoom = 15.0)) }
    LaunchedEffect(telemetry.latitude, telemetry.longitude, telemetry.hasFix) {
        if (telemetry.hasFix) {
            miniViewport = miniViewport.copy(centerLat = telemetry.latitude, centerLon = telemetry.longitude)
        }
    }

    // Backtrack target selector: Start -> Parked Car -> First Saved Place
    var backtrackModeIdx by remember { mutableIntStateOf(0) }
    val trackStartLabel = stringResource(R.string.live_backtrack_track_start)
    val backtrackGuidance = remember(telemetry, latestParking, savedPlaces, backtrackModeIdx, trackStartLabel) {
        if (!telemetry.hasFix) return@remember null
        when (backtrackModeIdx) {
            0 -> if (telemetry.startLatitude != null && telemetry.startLongitude != null) {
                BacktrackCalculator.calculate(
                    telemetry.latitude, telemetry.longitude, telemetry.altitudeM,
                    telemetry.bearingDeg, telemetry.speedMps,
                    trackStartLabel, telemetry.startLatitude!!, telemetry.startLongitude!!, telemetry.startAltitudeM
                )
            } else null
            1 -> latestParking?.let { p ->
                BacktrackCalculator.calculate(
                    telemetry.latitude, telemetry.longitude, telemetry.altitudeM,
                    telemetry.bearingDeg, telemetry.speedMps,
                    p.title, p.latitude, p.longitude, p.altitudeM
                )
            }
            else -> savedPlaces.firstOrNull()?.let { pl ->
                BacktrackCalculator.calculate(
                    telemetry.latitude, telemetry.longitude, telemetry.altitudeM,
                    telemetry.bearingDeg, telemetry.speedMps,
                    pl.name, pl.latitude, pl.longitude, null
                )
            }
        }
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
        // Header + status badge
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = VektorColors.Cyan
                    )
                    Text(
                        text = if (telemetry.hasFix) {
                            GeoMath.formatCoordinate(telemetry.latitude, telemetry.longitude, settings.coordinateFormat)
                        } else {
                            stringResource(R.string.live_no_fix)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusPill(trackingState)
            }
        }

        // Permission banner
        if (!hasLocationPerm) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.live_permission_needed),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Button(onClick = {
                            permissionLauncher.launch(requiredPermissions)
                        }) {
                            Text(stringResource(R.string.live_grant_permission))
                        }
                    }
                }
            }
        }

        // Crash / Reboot Recovery Banner
        if (settings.trackingWasInterrupted && trackingState == TrackingState.IDLE) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF2B1C06)),
                    border = BorderStroke(1.dp, VektorColors.Amber),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = VektorColors.Amber)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.live_interrupted_banner),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White
                            )
                        }
                        TextButton(onClick = {
                            if (hasLocationPerm) {
                                LocationTrackerService.start(context, resumeExisting = true)
                            }
                        }) {
                            Text(stringResource(R.string.live_resume_session), color = VektorColors.Amber)
                        }
                    }
                }
            }
        }

        // Primary Hero Speedometer + Transport Mode + Primary Controls
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(20.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = FormatUtils.formatSpeedNumber(telemetry.speedMps, settings.unitSystem),
                                fontSize = 52.sp,
                                fontWeight = FontWeight.Black,
                                color = VektorColors.Cyan,
                                lineHeight = 54.sp
                            )
                            Text(
                                text = "${FormatUtils.speedUnitLabel(settings.unitSystem)} • ${stringResource(telemetry.transportMode.labelRes())}",
                                style = MaterialTheme.typography.labelMedium,
                                color = VektorColors.forTransportMode(telemetry.transportMode)
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = FormatUtils.formatDistance(telemetry.distanceMeters, settings.unitSystem),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = FormatUtils.formatDuration(telemetry.totalDurationMs),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Control Buttons Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        when (trackingState) {
                            TrackingState.IDLE -> {
                                Button(
                                    onClick = {
                                        if (hasLocationPerm) {
                                            LocationTrackerService.start(context)
                                        } else {
                                            permissionLauncher.launch(requiredPermissions)
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = VektorColors.Emerald)
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.action_start), fontWeight = FontWeight.Bold)
                                }
                            }
                            TrackingState.RECORDING, TrackingState.AUTO_PAUSED -> {
                                Button(
                                    onClick = { LocationTrackerService.pause(context) },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = VektorColors.Amber)
                                ) {
                                    Icon(Icons.Default.Pause, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_pause))
                                }
                                Button(
                                    onClick = { LocationTrackerService.stop(context) },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = VektorColors.Coral)
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_stop))
                                }
                            }
                            TrackingState.PAUSED -> {
                                Button(
                                    onClick = { LocationTrackerService.resume(context) },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = VektorColors.Emerald)
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_resume))
                                }
                                Button(
                                    onClick = { LocationTrackerService.stop(context) },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = VektorColors.Coral)
                                ) {
                                    Icon(Icons.Default.Stop, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.action_stop))
                                }
                            }
                        }
                    }

                    // Quick Pin & Park Car Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                waypointCategory = WaypointCategory.POI
                                waypointTitle = ""
                                waypointNote = ""
                                showWaypointDialog = true
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_pin))
                        }
                        OutlinedButton(
                            onClick = {
                                val lat: Double?
                                val lon: Double?
                                val alt: Double
                                if (telemetry.hasFix) {
                                    lat = telemetry.latitude
                                    lon = telemetry.longitude
                                    alt = telemetry.altitudeM
                                } else {
                                    val last = LocationTrackerService.getBestLastKnownLocation(context)
                                    lat = last?.latitude
                                    lon = last?.longitude
                                    alt = last?.altitude ?: 0.0
                                }
                                if (lat != null && lon != null) {
                                    scope.launch {
                                        repo.addWaypoint(
                                            latitude = lat,
                                            longitude = lon,
                                            altitudeM = alt,
                                            title = context.getString(R.string.waypoint_parked_car),
                                            category = WaypointCategory.PARKING
                                        )
                                        snackbarHostState.showSnackbar(
                                            context.getString(R.string.snackbar_parked_car_saved)
                                        )
                                    }
                                    backtrackModeIdx = 1
                                } else {
                                    scope.launch {
                                        snackbarHostState.showSnackbar(
                                            context.getString(R.string.snackbar_no_gps_fix)
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.LocalParking, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.action_park_car))
                        }
                    }
                }
            }
        }

        // Tracking Profile Selector Chips
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TrackingProfile.entries.forEach { prof ->
                    FilterChip(
                        selected = settings.trackingProfile == prof,
                        onClick = { scope.launch { container.settingsRepository.setTrackingProfile(prof) } },
                        label = { Text(prof.localizedLabel(settings.customIntervalMs / 1000L)) }
                    )
                }
            }
        }

        // Telemetry Metrics Grid (2 rows x 4 cards)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = stringResource(R.string.live_altitude),
                        value = FormatUtils.formatAltitude(telemetry.altitudeM, settings.unitSystem),
                        accent = VektorColors.Emerald,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = stringResource(R.string.live_elev_gain),
                        value = "+${FormatUtils.formatAltitude(telemetry.elevationGainM, settings.unitSystem)}",
                        accent = VektorColors.Amber,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = stringResource(R.string.live_grade),
                        value = FormatUtils.formatGrade(telemetry.gradePercent),
                        accent = VektorColors.gradeGradientColor(telemetry.gradePercent),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = stringResource(R.string.live_avg_speed),
                        value = FormatUtils.formatSpeed(telemetry.avgSpeedMps, settings.unitSystem),
                        accent = VektorColors.Sky,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = stringResource(R.string.live_max_speed),
                        value = FormatUtils.formatSpeed(telemetry.maxSpeedMps, settings.unitSystem),
                        accent = VektorColors.Coral,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = stringResource(R.string.live_accuracy),
                        value = FormatUtils.formatAccuracy(telemetry.accuracyM, settings.unitSystem),
                        accent = VektorColors.accuracyGradientColor(telemetry.accuracyM),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = stringResource(R.string.live_points),
                        value = "${telemetry.pointCount}",
                        accent = VektorColors.Cyan,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = stringResource(R.string.live_gap_speed),
                        value = if (telemetry.gradeAdjustedSpeedMps > 0.25f) {
                            FormatUtils.formatPace(telemetry.gradeAdjustedSpeedMps, settings.unitSystem)
                        } else {
                            "—"
                        },
                        accent = VektorColors.Violet,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = stringResource(R.string.live_battery),
                        value = batteryForecast.estimatedRemainingHours?.let { hrs ->
                            "${telemetry.batteryPercent}% • ${stringResource(R.string.live_batt_est_fmt, hrs)}"
                        } ?: "${telemetry.batteryPercent}%",
                        accent = if (telemetry.batteryPercent <= 20) VektorColors.Coral else VektorColors.Emerald,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Interactive Mini-Map Preview
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(185.dp)
                    .clickable { onOpenFullMap() }
            ) {
                Box(Modifier.fillMaxSize()) {
                    VektorMapCanvas(
                        viewport = miniViewport,
                        onViewportChange = { miniViewport = it },
                        trackSegments = if (activePoints.size >= 2) listOf(activePoints) else emptyList(),
                        mapStyle = settings.mapStyleMode,
                        onlineTilesAllowed = settings.onlineTilesAllowed,
                        tileCacheManager = container.mapTileCacheManager,
                        colorMode = settings.trackColorMode,
                        ghostTrackPoints = ghostPoints,
                        ghostMarkerPosition = ghostStatus?.ghostPosition,
                        currentLocation = if (telemetry.hasFix) GeoPoint(telemetry.latitude, telemetry.longitude) else null,
                        currentAccuracyM = telemetry.accuracyM,
                        currentBearingDeg = telemetry.bearingDeg,
                        unitSystem = settings.unitSystem,
                        interactive = false,
                        modifier = Modifier.fillMaxSize()
                    )
                    Text(
                        text = stringResource(R.string.live_tap_full_map),
                        color = VektorColors.Cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .background(Color(0xBB040A12), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // Active Ghost / Reference Route Pacer & Off-Route Guard Card
        if (ghostTrack != null) {
            item {
                val gs = ghostStatus
                val borderCol = if (gs?.isOffRoute == true) VektorColors.Coral else VektorColors.Violet
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.2.dp, borderCol),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.Route, contentDescription = null, tint = borderCol)
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = stringResource(R.string.live_ghost_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = ghostTrack!!.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = VektorColors.Violet,
                                        maxLines = 1
                                    )
                                }
                            }
                            TextButton(onClick = { scope.launch { repo.loadGhostTrack(null) } }) {
                                Text(stringResource(R.string.live_ghost_clear), color = VektorColors.Coral, fontSize = 12.sp)
                            }
                        }
                        if (gs != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (gs.isOffRoute) {
                                        stringResource(
                                            R.string.live_ghost_off_route_fmt,
                                            FormatUtils.formatDistance(gs.offRouteDistanceM, settings.unitSystem)
                                        )
                                    } else {
                                        stringResource(
                                            R.string.live_ghost_on_route_fmt,
                                            FormatUtils.formatDistance(gs.offRouteDistanceM, settings.unitSystem)
                                        )
                                    },
                                    color = if (gs.isOffRoute) VektorColors.Coral else VektorColors.Emerald,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                )
                                gs.ghostAheadOrBehindSec?.let { delta ->
                                    val formatted = FormatUtils.formatDurationCompact(kotlin.math.abs(delta) * 1000L)
                                    Text(
                                        text = if (delta >= 0L) {
                                            stringResource(R.string.live_ghost_ahead_fmt, formatted)
                                        } else {
                                            stringResource(R.string.live_ghost_behind_fmt, formatted)
                                        },
                                        color = if (delta >= 0L) VektorColors.Emerald else VektorColors.Amber,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                            Text(
                                text = stringResource(
                                    R.string.live_ghost_progress_fmt,
                                    (gs.progressFraction * 100f).toInt(),
                                    FormatUtils.formatDistance(gs.remainingDistanceM, settings.unitSystem),
                                    FormatUtils.formatAltitude(gs.remainingElevationGainM, settings.unitSystem)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Offline Astronomical Daylight & Sunset Safety Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            Icons.Default.WbSunny,
                            contentDescription = null,
                            tint = if (solarInfo.isDaylight) VektorColors.Amber else VektorColors.Sky
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.live_solar_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            val detail = when {
                                solarInfo.isPolarDay -> stringResource(R.string.live_solar_polar_day)
                                solarInfo.isPolarNight -> stringResource(R.string.live_solar_polar_night)
                                solarInfo.sunriseEpochMs != null && solarInfo.sunsetEpochMs != null ->
                                    stringResource(
                                        R.string.live_solar_times_fmt,
                                        FormatUtils.formatTime(solarInfo.sunriseEpochMs),
                                        FormatUtils.formatTime(solarInfo.sunsetEpochMs),
                                        solarInfo.solarElevationDeg
                                    )
                                else -> "—"
                            }
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    val remMins = solarInfo.minutesUntilSunset
                    val minsToRise = solarInfo.minutesUntilSunrise
                    Text(
                        text = when {
                            remMins != null && remMins > 0L -> stringResource(
                                R.string.live_solar_remaining_fmt,
                                FormatUtils.formatDurationCompact(remMins * 60_000L)
                            )
                            minsToRise != null && minsToRise > 0L -> stringResource(
                                R.string.live_solar_sunrise_in_fmt,
                                FormatUtils.formatDurationCompact(minsToRise * 60_000L)
                            )
                            solarInfo.isPolarDay -> "24h"
                            else -> stringResource(R.string.live_solar_after_sunset)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = when {
                            remMins != null && remMins < 60L -> VektorColors.Coral
                            minsToRise != null -> VektorColors.Sky
                            else -> VektorColors.Amber
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Backtrack Compass Radar Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Explore, contentDescription = null, tint = VektorColors.Amber)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.live_backtrack_radar),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(
                                stringResource(R.string.live_backtrack_start),
                                stringResource(R.string.live_backtrack_car),
                                stringResource(R.string.live_backtrack_place)
                            ).forEachIndexed { idx, lbl ->
                                FilterChip(
                                    selected = backtrackModeIdx == idx,
                                    onClick = { backtrackModeIdx = idx },
                                    label = { Text(lbl, fontSize = 11.sp) }
                                )
                            }
                        }
                    }

                    if (backtrackGuidance != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(backtrackGuidance.targetName, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = "${FormatUtils.formatDistance(backtrackGuidance.distanceMeters, settings.unitSystem)} • " +
                                        "${backtrackGuidance.cardinalDirection} (${backtrackGuidance.trueBearingDeg.toInt()}°)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = VektorColors.Cyan
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                backtrackGuidance.estimatedEtaSeconds?.let { eta ->
                                    Text(
                                        text = stringResource(R.string.live_eta_fmt, FormatUtils.formatDurationCompact(eta * 1000L)),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = VektorColors.Emerald
                                    )
                                }
                                val toblerSec = BiomechanicsAnalyticsEngine.toblerEtaSeconds(
                                    backtrackGuidance.distanceMeters,
                                    backtrackGuidance.elevationDeltaMeters ?: 0.0
                                )
                                if (toblerSec > 0L) {
                                    Text(
                                        text = stringResource(
                                            R.string.live_tobler_eta_fmt,
                                            FormatUtils.formatDurationCompact(toblerSec * 1000L)
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = VektorColors.Amber
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.live_backtrack_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Barometer & Pressure Trend Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(
                    1.dp,
                    if (baro.stormWarning) VektorColors.Coral else MaterialTheme.colorScheme.outline
                ),
                shape = RoundedCornerShape(18.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.live_barometer),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        val pressureHpa = baro.pressureHpa
                        Text(
                            text = if (baro.available && pressureHpa != null) {
                                stringResource(R.string.live_baro_reading_fmt, pressureHpa, baro.trendHpaPerHour)
                            } else {
                                stringResource(R.string.live_baro_standby)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (baro.stormWarning) VektorColors.Coral else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (baro.stormWarning) {
                            Text(
                                text = stringResource(R.string.live_baro_storm),
                                style = MaterialTheme.typography.labelSmall,
                                color = VektorColors.Coral,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    baro.barometricAltitudeM?.let { bAlt ->
                        Text(
                            text = FormatUtils.formatAltitude(bAlt, settings.unitSystem),
                            style = MaterialTheme.typography.titleMedium,
                            color = VektorColors.Emerald,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // GNSS Satellite Skyplot Radar Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SatelliteAlt, contentDescription = null, tint = VektorColors.Cyan)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.live_gnss_skyplot),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    GnssSkyplotView(snapshot = gnss)
                }
            }
        }
        }
    }

    if (showWaypointDialog) {
        AlertDialog(
            onDismissRequest = { showWaypointDialog = false },
            title = { Text(stringResource(R.string.waypoint_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = waypointTitle,
                        onValueChange = { waypointTitle = it },
                        label = { Text(stringResource(R.string.waypoint_title_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = waypointNote,
                        onValueChange = { waypointNote = it },
                        label = { Text(stringResource(R.string.waypoint_note_hint)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        WaypointCategory.entries.forEach { cat ->
                            FilterChip(
                                selected = waypointCategory == cat,
                                onClick = { waypointCategory = cat },
                                label = { Text(stringResource(cat.labelRes()), fontSize = 11.sp) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val lastKnown = if (!telemetry.hasFix) {
                        LocationTrackerService.getBestLastKnownLocation(context)
                    } else {
                        null
                    }
                    val lat = when {
                        telemetry.hasFix -> telemetry.latitude
                        lastKnown != null -> lastKnown.latitude
                        else -> miniViewport.centerLat
                    }
                    val lon = when {
                        telemetry.hasFix -> telemetry.longitude
                        lastKnown != null -> lastKnown.longitude
                        else -> miniViewport.centerLon
                    }
                    val alt = when {
                        telemetry.hasFix -> telemetry.altitudeM
                        lastKnown != null -> lastKnown.altitude
                        else -> telemetry.altitudeM
                    }
                    val usedMapFallback = !telemetry.hasFix && lastKnown == null
                    val resolvedTitle = waypointTitle.ifBlank { waypointCategory.localizedLabel(context) }
                    val noteToSave = waypointNote
                    val categoryToSave = waypointCategory
                    scope.launch {
                        repo.addWaypoint(
                            latitude = lat,
                            longitude = lon,
                            altitudeM = alt,
                            title = resolvedTitle,
                            note = noteToSave,
                            category = categoryToSave
                        )
                        snackbarHostState.showSnackbar(
                            if (usedMapFallback) {
                                context.getString(R.string.snackbar_waypoint_saved_map_center, resolvedTitle)
                            } else {
                                context.getString(R.string.snackbar_waypoint_saved, resolvedTitle)
                            }
                        )
                    }
                    showWaypointDialog = false
                }) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showWaypointDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun StatusPill(state: TrackingState) {
    val (color, label) = when (state) {
        TrackingState.RECORDING -> VektorColors.Emerald to stringResource(R.string.status_recording)
        TrackingState.PAUSED -> VektorColors.Amber to stringResource(R.string.status_paused)
        TrackingState.AUTO_PAUSED -> VektorColors.Sky to stringResource(R.string.status_auto_paused)
        TrackingState.IDLE -> Color(0xFF64748B) to stringResource(R.string.status_ready)
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(6.dp))
        Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(Modifier.padding(10.dp)) {
            Text(
                text = label,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1
            )
        }
    }
}
