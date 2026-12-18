package com.vektorlog.gps.ui.map

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogContainer
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.MapOverlayMode
import com.vektorlog.gps.data.model.MapStyleMode
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TrackColorMode
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.domain.ExplorerTileEngine
import com.vektorlog.gps.domain.ExplorerTileSummary
import com.vektorlog.gps.domain.FogOfWarEngine
import com.vektorlog.gps.domain.GeoMath
import com.vektorlog.gps.domain.GeoPoint
import com.vektorlog.gps.domain.HeatmapEngine
import com.vektorlog.gps.ui.components.MapViewportState
import com.vektorlog.gps.ui.components.VektorMapCanvas
import com.vektorlog.gps.ui.fogRankLabelRes
import com.vektorlog.gps.ui.labelRes
import com.vektorlog.gps.ui.theme.VektorColors
import com.vektorlog.gps.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MapScreen(
    container: VektorLogContainer,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val tileBasePx = remember(density) { GeoMath.mapTileBasePx(density) }
    val overlayChipColors = FilterChipDefaults.filterChipColors(
        containerColor = Color(0xDD060D14),
        labelColor = Color(0xFFE6F1FA),
        selectedContainerColor = Color(0xEE0D4A38),
        selectedLabelColor = Color.White
    )
    val overlayChipBorder = FilterChipDefaults.filterChipBorder(
        enabled = true,
        selected = false,
        borderColor = Color(0x8050708A),
        selectedBorderColor = VektorColors.Emerald
    )
    val scope = rememberCoroutineScope()
    val repo = container.trackingRepository
    val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(VektorLogSettings())
    val telemetry by repo.liveTelemetry.collectAsStateWithLifecycle()
    val allPointCoords by repo.allPointCoordsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val activePoints by repo.activeTrackPoints.collectAsStateWithLifecycle()
    val allTracks by repo.allTracksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val waypoints by repo.allWaypointsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val savedPlaces by repo.allPlacesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val ghostPoints by repo.ghostTrackPoints.collectAsStateWithLifecycle()
    val ghostStatus by repo.ghostRouteStatus.collectAsStateWithLifecycle()

    var overlayMode by remember { mutableStateOf(MapOverlayMode.TRACKS) }
    var viewport by remember { mutableStateOf(MapViewportState(zoom = 13.5)) }
    var mapSizePx by remember { mutableStateOf(IntSize.Zero) }
    var initializedCenter by remember { mutableStateOf(false) }

    // Playback state (replays either active track or most recent recorded track!)
    var playbackPoints by remember { mutableStateOf<List<TrackPointEntity>>(emptyList()) }
    var playbackPlaying by remember { mutableStateOf(false) }
    var playbackIndex by remember { mutableIntStateOf(0) }
    var playbackSpeedMult by remember { mutableIntStateOf(5) }
    var showPlaybackBar by remember { mutableStateOf(false) }

    var showSavePlaceDialog by remember { mutableStateOf(false) }
    var placeName by remember { mutableStateOf("") }
    var placeIsPrivacy by remember { mutableStateOf(false) }
    var placeRadius by remember { mutableFloatStateOf(150f) }

    // Load latest track points for playback if activePoints is empty
    val latestTrackId = allTracks.firstOrNull()?.id
    LaunchedEffect(activePoints.size, latestTrackId) {
        playbackPoints = if (activePoints.size >= 2) {
            activePoints
        } else if (latestTrackId != null) {
            withContext(Dispatchers.IO) { repo.getPointsForTrack(latestTrackId) }
        } else {
            emptyList()
        }
        if (playbackIndex >= playbackPoints.size) playbackIndex = 0
    }

    // Center once on GPS fix or first track point
    LaunchedEffect(telemetry.hasFix, allPointCoords.size) {
        if (!initializedCenter) {
            if (telemetry.hasFix) {
                viewport = viewport.copy(centerLat = telemetry.latitude, centerLon = telemetry.longitude, zoom = 15.0)
                initializedCenter = true
            } else if (allPointCoords.isNotEmpty()) {
                val last = allPointCoords.last()
                viewport = viewport.copy(centerLat = last.latitude, centerLon = last.longitude, zoom = 13.5)
                initializedCenter = true
            } else {
                val lastKnown = com.vektorlog.gps.service.LocationTrackerService.getBestLastKnownLocation(context)
                if (lastKnown != null) {
                    viewport = viewport.copy(centerLat = lastKnown.latitude, centerLon = lastKnown.longitude, zoom = 14.5)
                    initializedCenter = true
                }
            }
        }
    }

    // Group historical coords into track segments preserving real grade/mode/accuracy for all 6 color modes
    val groupedTracks by produceState(
        initialValue = emptyList<List<TrackPointEntity>>(),
        allPointCoords,
        activePoints
    ) {
        value = withContext(Dispatchers.Default) {
            val byTrack = allPointCoords.groupBy { it.trackId }.values.map { list ->
                list.map {
                    TrackPointEntity(
                        trackId = it.trackId,
                        timestampMs = it.timestampMs,
                        latitude = it.latitude,
                        longitude = it.longitude,
                        altitudeM = it.altitudeM,
                        speedMps = it.speedMps,
                        gradePercent = it.gradePercent,
                        transportMode = it.transportMode,
                        accuracyM = it.accuracyM
                    )
                }
            }
            if (activePoints.size >= 2 && byTrack.none { it.firstOrNull()?.trackId == activePoints.first().trackId }) {
                byTrack + listOf(activePoints)
            } else {
                byTrack
            }
        }
    }

    val heatmap by produceState(
        initialValue = null as com.vektorlog.gps.domain.HeatmapResult?,
        allPointCoords,
        overlayMode
    ) {
        value = if (overlayMode == MapOverlayMode.HEATMAP) {
            withContext(Dispatchers.Default) { HeatmapEngine.build(allPointCoords, gridZoom = 15) }
        } else null
    }

    val fogStats by produceState(
        initialValue = null as com.vektorlog.gps.domain.FogOfWarStats?,
        allPointCoords,
        overlayMode
    ) {
        value = if (overlayMode == MapOverlayMode.FOG_OF_WAR) {
            withContext(Dispatchers.Default) { FogOfWarEngine.compute(allPointCoords) }
        } else null
    }

    val explorerTiles by produceState(
        initialValue = null as ExplorerTileSummary?,
        allPointCoords,
        overlayMode
    ) {
        value = if (overlayMode == MapOverlayMode.EXPLORER_TILES) {
            withContext(Dispatchers.Default) { ExplorerTileEngine.compute(allPointCoords) }
        } else null
    }

    // Playback animation ticker
    LaunchedEffect(playbackPlaying, playbackSpeedMult, playbackPoints.size) {
        if (playbackPlaying && playbackPoints.size >= 2) {
            while (playbackPlaying) {
                delay((320L / playbackSpeedMult).coerceAtLeast(16L))
                val next = playbackIndex + 1
                if (next >= playbackPoints.size) {
                    playbackPlaying = false
                } else {
                    playbackIndex = next
                    val pt = playbackPoints[next]
                    viewport = viewport.copy(centerLat = pt.latitude, centerLon = pt.longitude)
                }
            }
        }
    }

    val activePlaybackPoint = if (showPlaybackBar && playbackPoints.isNotEmpty()) {
        playbackPoints[playbackIndex.coerceIn(0, playbackPoints.lastIndex)]
    } else null

    val playbackTrail = if (showPlaybackBar && playbackPoints.size >= 2) {
        playbackPoints.subList(0, (playbackIndex + 1).coerceIn(1, playbackPoints.size))
    } else null

    Box(modifier = modifier.fillMaxSize()) {
        VektorMapCanvas(
            viewport = viewport,
            onViewportChange = { viewport = it },
            trackSegments = groupedTracks,
            mapStyle = settings.mapStyleMode,
            onlineTilesAllowed = settings.onlineTilesAllowed,
            tileCacheManager = container.mapTileCacheManager,
            overlayMode = overlayMode,
            colorMode = settings.trackColorMode,
            heatmap = heatmap,
            fogStats = fogStats,
            explorerTiles = explorerTiles,
            ghostTrackPoints = ghostPoints,
            ghostMarkerPosition = ghostStatus?.ghostPosition,
            waypoints = waypoints,
            savedPlaces = savedPlaces,
            currentLocation = if (telemetry.hasFix) GeoPoint(telemetry.latitude, telemetry.longitude) else null,
            currentAccuracyM = telemetry.accuracyM,
            currentBearingDeg = telemetry.bearingDeg,
            playbackPoint = activePlaybackPoint,
            playbackTrackUpToIndex = playbackTrail,
            unitSystem = settings.unitSystem,
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { mapSizePx = it }
        )

        // Top floating overlay controls: Overlay Mode + Style + Color Gradient
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = overlayMode == MapOverlayMode.TRACKS,
                    onClick = { overlayMode = MapOverlayMode.TRACKS },
                    colors = overlayChipColors,
                    border = overlayChipBorder,
                    label = { Text(stringResource(R.string.map_layer_tracks), fontSize = 12.sp) }
                )
                FilterChip(
                    selected = overlayMode == MapOverlayMode.HEATMAP,
                    onClick = { overlayMode = MapOverlayMode.HEATMAP },
                    colors = overlayChipColors,
                    border = overlayChipBorder,
                    label = { Text(stringResource(R.string.map_layer_heatmap), fontSize = 12.sp) }
                )
                FilterChip(
                    selected = overlayMode == MapOverlayMode.FOG_OF_WAR,
                    onClick = { overlayMode = MapOverlayMode.FOG_OF_WAR },
                    colors = overlayChipColors,
                    border = overlayChipBorder,
                    label = { Text(stringResource(R.string.map_layer_fog), fontSize = 12.sp) }
                )
                FilterChip(
                    selected = overlayMode == MapOverlayMode.EXPLORER_TILES,
                    onClick = { overlayMode = MapOverlayMode.EXPLORER_TILES },
                    colors = overlayChipColors,
                    border = overlayChipBorder,
                    label = { Text(stringResource(R.string.map_layer_explorer_tiles), fontSize = 12.sp) }
                )
                if (playbackPoints.size >= 2) {
                    FilterChip(
                        selected = showPlaybackBar,
                        onClick = {
                            showPlaybackBar = !showPlaybackBar
                            if (!showPlaybackBar) playbackPlaying = false
                        },
                        colors = overlayChipColors,
                        border = overlayChipBorder,
                        label = { Text(stringResource(R.string.map_playback_title), fontSize = 12.sp) }
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Map style pills
                val styles = listOf(
                    MapStyleMode.OFFLINE_TACTICAL to stringResource(R.string.map_style_offline),
                    MapStyleMode.CARTO_DARK to stringResource(R.string.map_style_dark),
                    MapStyleMode.OSM_STANDARD to stringResource(R.string.map_style_osm),
                    MapStyleMode.OPEN_TOPO to stringResource(R.string.map_style_topo)
                )
                styles.forEach { (style, label) ->
                    FilterChip(
                        selected = settings.mapStyleMode == style,
                        onClick = {
                            scope.launch {
                                if (style.requiresNetwork && !settings.onlineTilesAllowed) {
                                    container.settingsRepository.setOnlineTilesAllowed(true)
                                }
                                container.settingsRepository.setMapStyleMode(style)
                            }
                        },
                        colors = overlayChipColors,
                        border = overlayChipBorder,
                        label = { Text(label, fontSize = 11.sp) }
                    )
                }
            }

            if (overlayMode == MapOverlayMode.TRACKS) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TrackColorMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.trackColorMode == mode,
                            onClick = { scope.launch { container.settingsRepository.setTrackColorMode(mode) } },
                            colors = overlayChipColors,
                            border = overlayChipBorder,
                            label = { Text(stringResource(mode.labelRes()), fontSize = 10.sp) }
                        )
                    }
                }
            } else if (overlayMode == MapOverlayMode.FOG_OF_WAR) {
                val currentFog = fogStats
                if (currentFog != null) {
                    val rankLabel = stringResource(fogRankLabelRes(currentFog.rankTitleKey))
                    Text(
                        text = pluralStringResource(
                            R.plurals.map_fog_cleared_fmt,
                            currentFog.uniqueCellCount,
                            currentFog.uniqueCellCount,
                            FormatUtils.formatAreaKm2(currentFog.exploredAreaKm2),
                            currentFog.explorerLevel,
                            rankLabel
                        ),
                        color = VektorColors.Emerald,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .background(Color(0xCC040A12), RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            } else if (overlayMode == MapOverlayMode.EXPLORER_TILES) {
                val tiles = explorerTiles
                if (tiles != null) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.map_tiles_summary_fmt,
                            tiles.totalTilesZ14,
                            tiles.totalTilesZ14,
                            tiles.maxSquareSize,
                            tiles.maxClusterSize,
                            tiles.squadratinhosZ17
                        ),
                        color = VektorColors.Amber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .background(Color(0xCC040A12), RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }

        // Right-side map utility FABs (My Location, Fit Bounds, Save Place Here)
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SmallFloatingActionButton(
                onClick = {
                    if (telemetry.hasFix) {
                        viewport = viewport.copy(centerLat = telemetry.latitude, centerLon = telemetry.longitude, zoom = 15.5)
                    } else {
                        val last = com.vektorlog.gps.service.LocationTrackerService.getBestLastKnownLocation(context)
                        if (last != null) {
                            viewport = viewport.copy(centerLat = last.latitude, centerLon = last.longitude, zoom = 15.5)
                        }
                    }
                },
                containerColor = Color(0xDD0A141E),
                contentColor = VektorColors.Cyan
            ) {
                Icon(Icons.Default.MyLocation, contentDescription = stringResource(R.string.map_cd_center))
            }
            SmallFloatingActionButton(
                onClick = {
                    val pts = if (allPointCoords.isNotEmpty()) {
                        allPointCoords.map { GeoPoint(it.latitude, it.longitude) }
                    } else {
                        activePoints.map { GeoPoint(it.latitude, it.longitude) }
                    }
                    val bounds = GeoMath.computeBounds(pts)
                    if (bounds != null) {
                        val fitted = GeoMath.fitBoundsViewport(
                            bounds = bounds,
                            viewportWidthPx = mapSizePx.width.takeIf { it > 0 }?.toDouble() ?: 720.0,
                            viewportHeightPx = mapSizePx.height.takeIf { it > 0 }?.toDouble() ?: 1080.0,
                            paddingFraction = 0.78,
                            minZoom = 2.0,
                            maxZoom = 17.0,
                            tileSizePx = tileBasePx
                        )
                        viewport = MapViewportState(fitted.centerLat, fitted.centerLon, fitted.zoom)
                    }
                },
                containerColor = Color(0xDD0A141E),
                contentColor = VektorColors.Emerald
            ) {
                Icon(Icons.Default.CenterFocusStrong, contentDescription = stringResource(R.string.map_cd_fit_bounds))
            }
            SmallFloatingActionButton(
                onClick = {
                    placeName = ""
                    placeIsPrivacy = false
                    placeRadius = 150f
                    showSavePlaceDialog = true
                },
                containerColor = Color(0xDD0A141E),
                contentColor = VektorColors.Amber
            ) {
                Icon(Icons.Default.AddLocationAlt, contentDescription = stringResource(R.string.map_save_place_here))
            }
        }

        // Interactive Playback Scrubber Bar at bottom
        if (showPlaybackBar && playbackPoints.size >= 2 && activePlaybackPoint != null) {
            Card(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xEE081018)),
                border = BorderStroke(1.dp, VektorColors.Amber.copy(alpha = 0.6f)),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                if (playbackIndex >= playbackPoints.lastIndex) playbackIndex = 0
                                playbackPlaying = !playbackPlaying
                            }) {
                                Icon(
                                    imageVector = if (playbackPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = stringResource(R.string.action_play_pause),
                                    tint = VektorColors.Amber
                                )
                            }
                            Column {
                                Text(
                                    text = "${FormatUtils.formatSpeed(activePlaybackPoint.speedMps, settings.unitSystem)} • " +
                                        FormatUtils.formatAltitude(activePlaybackPoint.altitudeM, settings.unitSystem),
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "${FormatUtils.formatTime(activePlaybackPoint.timestampMs)} • ${stringResource(activePlaybackPoint.transportMode.labelRes())}",
                                    color = Color(0xFF9FB3C4),
                                    fontSize = 11.sp
                                )
                            }
                        }
                        TextButton(onClick = {
                            playbackSpeedMult = when (playbackSpeedMult) {
                                1 -> 2
                                2 -> 5
                                5 -> 15
                                15 -> 60
                                else -> 1
                            }
                        }) {
                            Text("${playbackSpeedMult}×", color = VektorColors.Cyan, fontWeight = FontWeight.Bold)
                        }
                    }
                    Slider(
                        value = playbackIndex.toFloat(),
                        onValueChange = {
                            playbackIndex = it.toInt().coerceIn(0, playbackPoints.lastIndex)
                            val p = playbackPoints[playbackIndex]
                            viewport = viewport.copy(centerLat = p.latitude, centerLon = p.longitude)
                        },
                        valueRange = 0f..playbackPoints.lastIndex.toFloat()
                    )
                }
            }
        }
    }

    if (showSavePlaceDialog) {
        AlertDialog(
            onDismissRequest = { showSavePlaceDialog = false },
            title = { Text(stringResource(R.string.map_save_place_here)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = GeoMath.formatCoordinate(viewport.centerLat, viewport.centerLon, settings.coordinateFormat),
                        style = MaterialTheme.typography.bodySmall,
                        color = VektorColors.Cyan
                    )
                    OutlinedTextField(
                        value = placeName,
                        onValueChange = { placeName = it },
                        label = { Text(stringResource(R.string.place_name_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(stringResource(R.string.place_radius_fmt, placeRadius.toInt()), fontSize = 12.sp)
                    Slider(
                        value = placeRadius,
                        onValueChange = { placeRadius = it },
                        valueRange = 50f..1500f
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = placeIsPrivacy, onCheckedChange = { placeIsPrivacy = it })
                        Text(stringResource(R.string.place_privacy_zone), fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val defaultPlaceName = context.getString(R.string.place_default_name)
                    scope.launch {
                        repo.addSavedPlace(
                            name = placeName.ifBlank { defaultPlaceName },
                            category = if (placeIsPrivacy) PlaceCategory.HOME else PlaceCategory.FAVORITE,
                            latitude = viewport.centerLat,
                            longitude = viewport.centerLon,
                            radiusMeters = placeRadius,
                            isPrivacyZone = placeIsPrivacy,
                            notifyOnEnter = !placeIsPrivacy,
                            notifyOnExit = false
                        )
                    }
                    showSavePlaceDialog = false
                }) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePlaceDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}
