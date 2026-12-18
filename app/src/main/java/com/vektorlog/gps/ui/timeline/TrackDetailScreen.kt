package com.vektorlog.gps.ui.timeline

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlin.math.abs
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogContainer
import com.vektorlog.gps.data.model.TrackColorMode
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.domain.AutoLapEngine
import com.vektorlog.gps.domain.AutoLapResult
import com.vektorlog.gps.domain.BestEffortsEngine
import com.vektorlog.gps.domain.BestEffortsResult
import com.vektorlog.gps.domain.BiomechanicsAnalyticsEngine
import com.vektorlog.gps.domain.BiomechanicsSummary
import com.vektorlog.gps.domain.CarbonMobilityEngine
import com.vektorlog.gps.domain.ClimbAnalysisResult
import com.vektorlog.gps.domain.ClimbDetectionEngine
import com.vektorlog.gps.domain.GeoMath
import com.vektorlog.gps.domain.GeoPoint
import com.vektorlog.gps.domain.GnssGeometryEngine
import com.vektorlog.gps.domain.KinematicDynamicsEngine
import com.vektorlog.gps.domain.KinematicDynamicsSummary
import com.vektorlog.gps.domain.PacingAnalysis
import com.vektorlog.gps.domain.PacingAndZonesEngine
import com.vektorlog.gps.domain.RouteMatchSummary
import com.vektorlog.gps.domain.RouteSimilarityEngine
import com.vektorlog.gps.domain.TrackAnalyticsEngine
import com.vektorlog.gps.domain.TrackQualityAudit
import com.vektorlog.gps.ui.components.FrictionCircleChart
import com.vektorlog.gps.ui.components.GradeDistributionBar
import com.vektorlog.gps.ui.components.MapViewportState
import com.vektorlog.gps.ui.components.SpeedZonesBarChart
import com.vektorlog.gps.ui.components.TelemetryLineChart
import com.vektorlog.gps.ui.components.VektorMapCanvas
import com.vektorlog.gps.ui.labelRes
import com.vektorlog.gps.ui.theme.VektorColors
import com.vektorlog.gps.util.FormatUtils
import com.vektorlog.gps.util.RouteCardRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackDetailScreen(
    container: VektorLogContainer,
    trackId: Long,
    onBack: () -> Unit,
    onOpenTrack: (Long) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val repo = container.trackingRepository

    val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(VektorLogSettings())
    val track by remember(trackId) { repo.observeTrack(trackId) }.collectAsStateWithLifecycle(initialValue = null)
    val points by remember(trackId) { repo.observePointsForTrack(trackId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val waypoints by remember(trackId) { repo.observeWaypointsForTrack(trackId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val allTracks by repo.allTracksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeGhost by repo.ghostTrack.collectAsStateWithLifecycle()

    val analytics = remember(track, points, settings.unitSystem) {
        TrackAnalyticsEngine.analyzeTrack(track, points, settings.unitSystem)
    }

    val biomechanics by produceState<BiomechanicsSummary?>(initialValue = null, track, points) {
        value = if (points.size >= 2) {
            withContext(Dispatchers.Default) {
                BiomechanicsAnalyticsEngine.analyze(points, track?.transportMode ?: TransportMode.UNKNOWN)
            }
        } else null
    }
    val climbAnalysis by produceState<ClimbAnalysisResult?>(initialValue = null, points) {
        value = if (points.size >= 4) {
            withContext(Dispatchers.Default) { ClimbDetectionEngine.detectClimbs(points) }
        } else null
    }
    val bestEfforts by produceState<BestEffortsResult?>(initialValue = null, track, points) {
        value = if (points.size >= 2) {
            withContext(Dispatchers.Default) {
                BestEffortsEngine.analyzeTrack(points, trackId, track?.name ?: "")
            }
        } else null
    }
    val pacingAnalysis by produceState<PacingAnalysis?>(initialValue = null, track, points, analytics.splits) {
        value = if (points.size >= 2) {
            withContext(Dispatchers.Default) {
                PacingAndZonesEngine.analyze(points, track?.transportMode ?: TransportMode.UNKNOWN, analytics.splits)
            }
        } else null
    }
    val kinematics by produceState<KinematicDynamicsSummary?>(initialValue = null, points) {
        value = if (points.size >= 3) {
            withContext(Dispatchers.Default) { KinematicDynamicsEngine.analyze(points) }
        } else null
    }
    val autoLaps by produceState<AutoLapResult?>(initialValue = null, points) {
        value = if (points.size >= 6) {
            withContext(Dispatchers.Default) { AutoLapEngine.detectLaps(points) }
        } else null
    }
    val qualityAudit by produceState<TrackQualityAudit?>(initialValue = null, points) {
        value = if (points.size >= 2) {
            withContext(Dispatchers.Default) { GnssGeometryEngine.auditTrack(points) }
        } else null
    }
    val routeMatches by produceState<RouteMatchSummary?>(initialValue = null, track, points, allTracks) {
        val t = track
        value = if (t != null && points.size >= 4 && allTracks.size >= 2) {
            val candidateIds = withContext(Dispatchers.Default) {
                RouteSimilarityEngine.selectCandidateTrackIds(t, points, allTracks)
            }
            if (candidateIds.isEmpty()) {
                null
            } else {
                val candidateCoords = withContext(Dispatchers.IO) {
                    repo.getPointCoordsForTracks(candidateIds)
                }
                withContext(Dispatchers.Default) {
                    val coordsByTrack = candidateCoords.groupBy { it.trackId }
                    RouteSimilarityEngine.findMatchedRoutes(t, points, allTracks, coordsByTrack)
                }
            }
        } else null
    }
    val carbonMetrics = remember(analytics.distanceMeters, track?.transportMode) {
        CarbonMobilityEngine.computeTrack(analytics.distanceMeters, track?.transportMode ?: TransportMode.UNKNOWN)
    }

    var viewport by remember { mutableStateOf(MapViewportState()) }
    var mapSizePx by remember { mutableStateOf(IntSize.Zero) }
    var fittedForTrack by remember(trackId) { mutableStateOf(false) }
    var colorMode by remember { mutableStateOf(TrackColorMode.SPEED) }
    var playbackPlaying by remember { mutableStateOf(false) }
    var playbackIdx by remember { mutableIntStateOf(0) }
    var playbackSpeed by remember { mutableIntStateOf(5) }

    var showEditDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showTrimDialog by remember { mutableStateOf(false) }
    var trimRange by remember { mutableStateOf(0.05f..0.95f) }
    var editName by remember { mutableStateOf("") }
    var editNotes by remember { mutableStateOf("") }
    var editTags by remember { mutableStateOf("") }
    var editMode by remember { mutableStateOf(TransportMode.UNKNOWN) }

    LaunchedEffect(trackId, points.size, mapSizePx, fittedForTrack) {
        if (points.isNotEmpty() && !fittedForTrack && mapSizePx.width > 0 && mapSizePx.height > 0) {
            val bounds = GeoMath.computeBounds(points.map { GeoPoint(it.latitude, it.longitude) })
            if (bounds != null) {
                val fitted = GeoMath.fitBoundsViewport(
                    bounds = bounds,
                    viewportWidthPx = mapSizePx.width.toDouble(),
                    viewportHeightPx = mapSizePx.height.toDouble(),
                    paddingFraction = 0.78,
                    minZoom = 2.0,
                    maxZoom = 17.5
                )
                viewport = MapViewportState(fitted.centerLat, fitted.centerLon, fitted.zoom)
                fittedForTrack = true
            }
        }
        if (points.isNotEmpty() && playbackIdx >= points.size) playbackIdx = 0
    }

    LaunchedEffect(playbackPlaying, playbackSpeed, points.size) {
        if (playbackPlaying && points.size >= 2) {
            while (playbackPlaying) {
                delay((300L / playbackSpeed).coerceAtLeast(16L))
                val next = playbackIdx + 1
                if (next >= points.size) {
                    playbackPlaying = false
                } else {
                    playbackIdx = next
                }
            }
        }
    }

    fun shareExportFile(format: String) {
        scope.launch {
            val payload = withContext(Dispatchers.IO) {
                repo.exportTrack(trackId, format, settings.privacyRedactionOnExport)
            } ?: return@launch
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val outFile = File(dir, payload.fileName)
            withContext(Dispatchers.IO) { outFile.writeText(payload.content) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = payload.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, context.getString(R.string.track_export_chooser, payload.fileName)))
            if (payload.redactedPoints > 0) {
                snackbarHostState.showSnackbar(
                    context.getString(R.string.track_export_redacted_snackbar, payload.redactedPoints)
                )
            }
        }
    }

    fun shareOledCard() {
        val t = track ?: return
        scope.launch {
            val zones = withContext(Dispatchers.IO) { repo.getPrivacyZones() }
            val file = withContext(Dispatchers.IO) {
                RouteCardRenderer.renderToFile(
                    context = context,
                    track = t,
                    points = points,
                    privacyZones = zones,
                    redactPrivacy = settings.privacyRedactionOnExport,
                    unitSystem = settings.unitSystem
                )
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, context.getString(R.string.action_share_card)))
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(track?.name ?: stringResource(R.string.track_detail_title), maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(onClick = {
                        track?.let {
                            editName = it.name
                            editNotes = it.notes
                            editTags = it.tags
                            editMode = it.transportMode
                            showEditDialog = true
                        }
                    }) {
                        Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.action_edit))
                    }
                    IconButton(onClick = { showDeleteConfirm = true }) {
                        Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.action_delete), tint = VektorColors.Coral)
                    }
                }
            )
        }
    ) { pad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Interactive Map + Playback Bar
            item {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Column {
                        VektorMapCanvas(
                            viewport = viewport,
                            onViewportChange = { viewport = it },
                            trackSegments = if (points.size >= 2) listOf(points) else emptyList(),
                            mapStyle = settings.mapStyleMode,
                            onlineTilesAllowed = settings.onlineTilesAllowed,
                            tileCacheManager = container.mapTileCacheManager,
                            colorMode = colorMode,
                            waypoints = waypoints,
                            playbackPoint = points.getOrNull(playbackIdx),
                            playbackTrackUpToIndex = if (points.size >= 2) points.subList(0, (playbackIdx + 1).coerceIn(1, points.size)) else null,
                            unitSystem = settings.unitSystem,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(250.dp)
                                .onSizeChanged { mapSizePx = it }
                        )
                        if (points.size >= 2) {
                            Column(Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = {
                                            if (playbackIdx >= points.lastIndex) playbackIdx = 0
                                            playbackPlaying = !playbackPlaying
                                        }) {
                                            Icon(
                                                if (playbackPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                                contentDescription = null,
                                                tint = VektorColors.Amber
                                            )
                                        }
                                        val cur = points[playbackIdx.coerceIn(0, points.lastIndex)]
                                        Text(
                                            text = "${FormatUtils.formatTime(cur.timestampMs)} • " +
                                                "${FormatUtils.formatSpeed(cur.speedMps, settings.unitSystem)} • " +
                                                FormatUtils.formatAltitude(cur.altitudeM, settings.unitSystem),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    TextButton(onClick = {
                                        playbackSpeed = when (playbackSpeed) {
                                            1 -> 2; 2 -> 5; 5 -> 15; 15 -> 60; else -> 1
                                        }
                                    }) {
                                        Text("${playbackSpeed}×", color = VektorColors.Cyan)
                                    }
                                }
                                Slider(
                                    value = playbackIdx.toFloat(),
                                    onValueChange = { playbackIdx = it.toInt().coerceIn(0, points.lastIndex) },
                                    valueRange = 0f..points.lastIndex.toFloat()
                                )
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    TrackColorMode.entries.forEach { m ->
                                        FilterChip(
                                            selected = colorMode == m,
                                            onClick = { colorMode = m },
                                            label = { Text(stringResource(m.labelRes()), fontSize = 10.sp) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Summary Stats Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.track_detail_analytics), fontWeight = FontWeight.Bold)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            StatCol(stringResource(R.string.live_distance), FormatUtils.formatDistance(analytics.distanceMeters, settings.unitSystem))
                            StatCol(stringResource(R.string.track_stat_total), FormatUtils.formatDuration(analytics.totalDurationMs))
                            StatCol(stringResource(R.string.track_stat_moving), FormatUtils.formatDuration(analytics.movingDurationMs))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            StatCol(stringResource(R.string.live_avg_speed), FormatUtils.formatSpeed(analytics.avgSpeedMovingMps, settings.unitSystem))
                            StatCol(stringResource(R.string.live_max_speed), FormatUtils.formatSpeed(analytics.maxSpeedMps, settings.unitSystem))
                            StatCol(stringResource(R.string.track_stat_pace), FormatUtils.formatPace(analytics.avgSpeedMovingMps, settings.unitSystem))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            StatCol(stringResource(R.string.live_elev_gain), "+${FormatUtils.formatAltitude(analytics.elevationGainM, settings.unitSystem)}")
                            StatCol(stringResource(R.string.track_stat_descent), "-${FormatUtils.formatAltitude(analytics.elevationLossM, settings.unitSystem)}")
                            StatCol(
                                stringResource(R.string.live_battery),
                                analytics.batteryDrainedPct?.let { "-$it%" } ?: "—"
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.track_grade_distribution), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        GradeDistributionBar(analytics.gradeDistribution)
                        if (points.size >= 2) {
                            Spacer(Modifier.height(4.dp))
                            val isCurrentGhost = activeGhost?.id == trackId
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        if (isCurrentGhost) {
                                            repo.loadGhostTrack(null)
                                            snackbarHostState.showSnackbar(
                                                context.getString(R.string.track_ghost_cleared_snackbar)
                                            )
                                        } else {
                                            repo.loadGhostTrack(trackId)
                                            snackbarHostState.showSnackbar(
                                                context.getString(
                                                    R.string.track_ghost_loaded_snackbar,
                                                    track?.name ?: ""
                                                )
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    Icons.Default.Route,
                                    contentDescription = null,
                                    tint = if (isCurrentGhost) VektorColors.Emerald else VektorColors.Violet
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (isCurrentGhost) {
                                        stringResource(R.string.track_ghost_active_btn)
                                    } else {
                                        stringResource(R.string.track_follow_ghost)
                                    },
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }

            // Endurance Biomechanics, Mountain Profile & Carbon Footprint Card
            biomechanics?.let { bio ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.track_bio_title), fontWeight = FontWeight.Bold, color = VektorColors.Emerald)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                StatCol(stringResource(R.string.track_bio_gap), FormatUtils.formatPace(bio.avgGradeAdjustedSpeedMps, settings.unitSystem))
                                StatCol(stringResource(R.string.track_bio_calories), "${bio.estimatedCaloriesKcal} kcal")
                                StatCol(stringResource(R.string.track_bio_effort), String.format(Locale.US, "×%.2f", bio.metabolicEffortMultiplier))
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                StatCol(stringResource(R.string.track_bio_flat_equiv), FormatUtils.formatDistance(bio.flatEquivalentDistanceM, settings.unitSystem))
                                StatCol(stringResource(R.string.track_bio_tobler_eta), FormatUtils.formatDurationCompact(bio.toblerExpectedDurationMs))
                                StatCol(stringResource(R.string.track_bio_difficulty), stringResource(bio.trailDifficulty.labelRes()))
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                StatCol(
                                    stringResource(R.string.track_bio_co2_emitted),
                                    String.format(Locale.US, "%.2f kg", carbonMetrics.emittedCo2Kg)
                                )
                                StatCol(
                                    stringResource(R.string.track_bio_co2_saved),
                                    String.format(Locale.US, "%.2f kg", carbonMetrics.savedVsCarCo2Kg)
                                )
                            }
                        }
                    }
                }
            }

            // Categorized Climbs (Fiets Index HC / Cat 1..5 & VAM)
            climbAnalysis?.takeIf { it.climbs.isNotEmpty() }?.let { ca ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, VektorColors.Amber.copy(alpha = 0.55f)),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Terrain, contentDescription = null, tint = VektorColors.Amber)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.track_climbs_title), fontWeight = FontWeight.Bold)
                                }
                            }
                            Text(
                                text = stringResource(
                                    R.string.track_climbs_peak_vam_fmt,
                                    ca.peakVamMetersPerHour.toInt(),
                                    ca.hardestFietsIndex
                                ),
                                fontSize = 11.sp,
                                color = VektorColors.Amber
                            )
                            ca.climbs.take(8).forEach { cl ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            playbackIdx = cl.startPointIndex.coerceIn(0, points.lastIndex)
                                            val pt = points[playbackIdx]
                                            viewport = viewport.copy(centerLat = pt.latitude, centerLon = pt.longitude)
                                        }
                                        .padding(vertical = 3.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "${cl.category.badge} • " + stringResource(
                                                R.string.track_climb_row_fmt,
                                                FormatUtils.formatDistance(cl.distanceMeters, settings.unitSystem),
                                                FormatUtils.formatAltitude(cl.elevationGainM, settings.unitSystem),
                                                cl.avgGradePercent,
                                                cl.maxGradePercent
                                            ),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = stringResource(
                                                R.string.track_climb_vam_fi_fmt,
                                                cl.vamMetersPerHour.toInt(),
                                                cl.fietsIndex
                                            ),
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Sliding-Window Best Efforts & Speed-Duration Peak Curve
            bestEfforts?.takeIf { it.distanceEfforts.isNotEmpty() || it.speedDurationCurve.isNotEmpty() }?.let { be ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.EmojiEvents, contentDescription = null, tint = VektorColors.Amber)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.track_efforts_title), fontWeight = FontWeight.Bold)
                            }
                            be.distanceEfforts.forEach { ef ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(ef.label, fontWeight = FontWeight.Bold, color = VektorColors.Cyan, fontSize = 12.sp)
                                    Text(FormatUtils.formatDuration(ef.elapsedMs), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    Text(FormatUtils.formatPace(ef.avgSpeedMps, settings.unitSystem), fontSize = 12.sp, color = VektorColors.Emerald)
                                    Text(FormatUtils.formatSpeed(ef.avgSpeedMps, settings.unitSystem), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (be.speedDurationCurve.isNotEmpty()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.track_efforts_sdc_label),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    be.speedDurationCurve.forEach { pt ->
                                        Column {
                                            Text(pt.label, fontSize = 10.sp, color = VektorColors.Amber, fontWeight = FontWeight.Bold)
                                            Text(FormatUtils.formatSpeed(pt.peakAvgSpeedMps, settings.unitSystem), fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Speed/Pace Zones (Z1-Z5) & Negative/Positive Split Pacing Analysis
            pacingAnalysis?.let { pa ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.track_pacing_title), fontWeight = FontWeight.Bold)
                                Text(
                                    text = stringResource(pa.strategy.labelRes()),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = VektorColors.Cyan
                                )
                            }
                            Text(
                                text = stringResource(
                                    R.string.track_pacing_consistency_fmt,
                                    pa.pacingConsistencyScore,
                                    pa.fadePercent
                                ),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            SpeedZonesBarChart(zones = pa.zones)
                        }
                    }
                }
            }

            // Kinematics, G-G Friction Circle & Eco-Driving Smoothness Score
            kinematics?.let { kin ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Speed, contentDescription = null, tint = VektorColors.Cyan)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.track_kinematics_title), fontWeight = FontWeight.Bold)
                                }
                                Text(
                                    text = stringResource(R.string.track_kinematics_score_fmt, kin.ecoSmoothnessScore),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (kin.ecoSmoothnessScore >= 75) VektorColors.Emerald else VektorColors.Amber
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                FrictionCircleChart(samples = kin.ggSamples)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(
                                        text = stringResource(
                                            R.string.track_kinematics_peaks_fmt,
                                            kin.peakAccelerationG,
                                            kin.peakBrakingG,
                                            kin.peakLateralG
                                        ),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.track_kinematics_events_fmt,
                                            kin.harshAccelCount,
                                            kin.harshBrakeCount,
                                            kin.sharpCornerCount,
                                            kin.positiveKineticEnergyMps2
                                        ),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Automatic Circuit / Loop Laps Card
            autoLaps?.takeIf { it.laps.isNotEmpty() }?.let { lapRes ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, VektorColors.Cyan.copy(alpha = 0.5f)),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(stringResource(R.string.track_laps_title), fontWeight = FontWeight.Bold)
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.track_laps_summary_fmt,
                                        lapRes.laps.size,
                                        lapRes.laps.size,
                                        lapRes.lapConsistencyPct
                                    ),
                                    fontSize = 11.sp,
                                    color = VektorColors.Cyan
                                )
                            }
                            lapRes.laps.take(15).forEach { lap ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        text = stringResource(
                                            R.string.track_lap_row_fmt,
                                            lap.lapNumber,
                                            FormatUtils.formatDistance(lap.distanceMeters, settings.unitSystem),
                                            FormatUtils.formatDuration(lap.durationMs),
                                            FormatUtils.formatSpeed(lap.avgSpeedMps, settings.unitSystem)
                                        ),
                                        fontSize = 12.sp,
                                        color = if (lap.isFastestLap) VektorColors.Emerald else MaterialTheme.colorScheme.onSurface
                                    )
                                    if (lap.isFastestLap) {
                                        Text(
                                            text = stringResource(R.string.track_lap_fastest_badge),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = VektorColors.Emerald
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Discrete Fréchet Matched Routes & Personal Segment PRs
            routeMatches?.let { rm ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, VektorColors.Violet.copy(alpha = 0.55f)),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(stringResource(R.string.track_matches_title), fontWeight = FontWeight.Bold)
                                Text(
                                    text = if (rm.isPersonalBest) {
                                        stringResource(R.string.track_matches_pr_badge)
                                    } else {
                                        pluralStringResource(
                                            R.plurals.track_matches_rank_fmt,
                                            rm.totalMatchedEfforts,
                                            rm.currentTrackRank,
                                            rm.totalMatchedEfforts
                                        )
                                    },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (rm.isPersonalBest) VektorColors.Amber else VektorColors.Violet
                                )
                            }
                            rm.matchedEfforts.take(6).forEach { m ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenTrack(m.trackId) }
                                        .padding(vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "#${m.rank} ${m.trackName}" + if (m.isReversedDirection) {
                                                " (${stringResource(R.string.track_matches_reversed)})"
                                            } else "",
                                            fontSize = 12.sp,
                                            fontWeight = if (m.trackId == trackId) FontWeight.Bold else FontWeight.Normal,
                                            color = if (m.trackId == trackId) VektorColors.Cyan else MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = if (m.rank == 1) {
                                                "${FormatUtils.formatDuration(m.durationMs)} • ${FormatUtils.formatSpeed(m.avgSpeedMps, settings.unitSystem)}"
                                            } else {
                                                stringResource(
                                                    R.string.track_matches_delta_fmt,
                                                    FormatUtils.formatDurationCompact(m.deltaFromPrMs),
                                                    m.similarityPercent
                                                )
                                            },
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        text = FormatUtils.formatDateTime(m.startedAtMs).take(10),
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // GNSS Signal Integrity & Multipath Quality Audit Card
            qualityAudit?.let { qa ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = VektorColors.Emerald)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.track_audit_title), fontWeight = FontWeight.Bold)
                                }
                                Text(
                                    text = stringResource(R.string.track_audit_grade_fmt, qa.grade, qa.integrityScore),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (qa.integrityScore >= 80) VektorColors.Emerald else VektorColors.Amber
                                )
                            }
                            Text(
                                text = stringResource(
                                    R.string.track_audit_acc_fmt,
                                    qa.meanAccuracyM,
                                    qa.p95AccuracyM,
                                    qa.avgSatellites
                                ),
                                fontSize = 12.sp
                            )
                            Text(
                                text = stringResource(
                                    R.string.track_audit_meta_fmt,
                                    qa.medianIntervalSec,
                                    qa.suspectedMultipathSpikes,
                                    qa.signalGaps.size
                                ),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Speed & Elevation Profile Charts
            if (points.size >= 2) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            TelemetryLineChart(
                                values = points.map { it.speedMps },
                                lineColor = VektorColors.Cyan,
                                minLabel = stringResource(R.string.track_chart_speed),
                                maxLabel = stringResource(
                                    R.string.track_chart_peak_fmt,
                                    FormatUtils.formatSpeed(analytics.maxSpeedMps, settings.unitSystem)
                                )
                            )
                            TelemetryLineChart(
                                values = points.map { it.altitudeM.toFloat() },
                                lineColor = VektorColors.Emerald,
                                minLabel = stringResource(
                                    R.string.track_chart_elevation_fmt,
                                    FormatUtils.formatAltitude(analytics.minAltitudeM, settings.unitSystem)
                                ),
                                maxLabel = stringResource(
                                    R.string.track_chart_peak_fmt,
                                    FormatUtils.formatAltitude(analytics.maxAltitudeM, settings.unitSystem)
                                )
                            )
                        }
                    }
                }
            }

            // Distance Splits Table
            if (analytics.splits.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(R.string.track_detail_splits), fontWeight = FontWeight.Bold)
                            analytics.splits.take(25).forEach { sp ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("#${sp.splitIndex}", fontWeight = FontWeight.Bold, color = VektorColors.Cyan)
                                    Text(FormatUtils.formatDistance(sp.distanceMeters, settings.unitSystem), fontSize = 12.sp)
                                    Text(FormatUtils.formatPace(sp.avgSpeedMps, settings.unitSystem), fontSize = 12.sp)
                                    Text(FormatUtils.formatSpeed(sp.avgSpeedMps, settings.unitSystem), fontSize = 12.sp)
                                    val elevSign = if (sp.elevationDeltaM >= 0) "+" else "-"
                                    Text(
                                        text = "$elevSign${FormatUtils.formatAltitude(abs(sp.elevationDeltaM), settings.unitSystem)}",
                                        fontSize = 12.sp,
                                        color = if (sp.elevationDeltaM >= 0) VektorColors.Emerald else VektorColors.Sky
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Export & Share OLED Route Story Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.track_export_share_title), fontWeight = FontWeight.Bold)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("GPX", "KML", "GeoJSON", "CSV").forEach { fmt ->
                                OutlinedButton(
                                    onClick = { shareExportFile(fmt) },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                                ) {
                                    Text(fmt, fontSize = 11.sp)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { shareExportFile("TCX") },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                            ) {
                                Text("TCX", fontSize = 11.sp)
                            }
                            OutlinedButton(
                                onClick = { shareExportFile("NMEA") },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                            ) {
                                Text("NMEA", fontSize = 11.sp)
                            }
                            OutlinedButton(
                                onClick = { shareExportFile("REPORT") },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                            ) {
                                Text(stringResource(R.string.track_export_report), fontSize = 11.sp)
                            }
                        }
                        Button(
                            onClick = { shareOledCard() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_share_card))
                        }
                    }
                }
            }

            // Track Post-Processing Toolkit
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Build, contentDescription = null, tint = VektorColors.Amber)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.track_detail_toolkit), fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val removed = repo.simplifyTrack(trackId, 5.0)
                                    snackbarHostState.showSnackbar(
                                        context.resources.getQuantityString(R.plurals.track_snackbar_simplified, removed, removed)
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.track_toolkit_simplify))
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val removed = repo.cleanTrackOutliers(trackId)
                                    snackbarHostState.showSnackbar(
                                        context.resources.getQuantityString(R.plurals.track_snackbar_outliers, removed, removed)
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.track_toolkit_outliers))
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val ok = withContext(Dispatchers.Default) { repo.smoothTrackRts(trackId) }
                                    if (ok) {
                                        snackbarHostState.showSnackbar(
                                            context.getString(R.string.track_snackbar_rts_done)
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.track_toolkit_rts))
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val ok = withContext(Dispatchers.Default) { repo.smoothTrackElevation(trackId) }
                                    if (ok) {
                                        snackbarHostState.showSnackbar(
                                            context.getString(R.string.track_snackbar_elev_done)
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.track_toolkit_elev_smooth))
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val inserted = withContext(Dispatchers.Default) { repo.repairTrackSignalGaps(trackId) }
                                    val msg = if (inserted > 0) {
                                        context.resources.getQuantityString(
                                            R.plurals.track_snackbar_gaps_repaired,
                                            inserted,
                                            inserted
                                        )
                                    } else {
                                        context.getString(R.string.track_snackbar_no_gaps)
                                    }
                                    snackbarHostState.showSnackbar(msg)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.track_toolkit_repair_gaps))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    trimRange = 0.05f..0.95f
                                    showTrimDialog = true
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.track_toolkit_trim), fontSize = 11.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        val frac = if (points.size >= 4 && playbackIdx in 1 until points.lastIndex) {
                                            (playbackIdx.toFloat() / points.lastIndex.toFloat()).coerceIn(0.1f, 0.9f)
                                        } else {
                                            0.5f
                                        }
                                        val secondId = repo.splitTrackAtFraction(trackId, frac)
                                        if (secondId != null) {
                                            fittedForTrack = false
                                            snackbarHostState.showSnackbar(
                                                context.getString(R.string.track_snackbar_split, (frac * 100).toInt())
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.track_toolkit_split), fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditDialog) {
        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            title = { Text(stringResource(R.string.track_edit_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editName,
                        onValueChange = { editName = it },
                        label = { Text(stringResource(R.string.track_edit_name_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = editNotes,
                        onValueChange = { editNotes = it },
                        label = { Text(stringResource(R.string.track_edit_notes_label)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = editTags,
                        onValueChange = { editTags = it },
                        label = { Text(stringResource(R.string.track_edit_tags_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TransportMode.entries.forEach { m ->
                            FilterChip(
                                selected = editMode == m,
                                onClick = { editMode = m },
                                label = { Text(stringResource(m.labelRes()), fontSize = 10.sp) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        repo.updateTrackMetadata(trackId, editName, editNotes, editTags, editMode)
                    }
                    showEditDialog = false
                }) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.track_delete_confirm_title)) },
            text = { Text(stringResource(R.string.track_delete_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    scope.launch {
                        repo.deleteTrack(trackId)
                        onBack()
                    }
                }) {
                    Text(stringResource(R.string.action_delete), color = VektorColors.Coral)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showTrimDialog) {
        AlertDialog(
            onDismissRequest = { showTrimDialog = false },
            title = { Text(stringResource(R.string.track_toolkit_trim)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(
                            R.string.track_trim_keep_fmt,
                            (trimRange.start * 100).toInt(),
                            (trimRange.endInclusive * 100).toInt()
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    RangeSlider(
                        value = trimRange,
                        onValueChange = { r ->
                            if (r.endInclusive - r.start >= 0.10f) {
                                trimRange = r
                            }
                        },
                        valueRange = 0f..1f
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val startF = trimRange.start
                    val endF = trimRange.endInclusive
                    showTrimDialog = false
                    scope.launch {
                        val removed = repo.trimTrack(trackId, startF, endF)
                        fittedForTrack = false
                        snackbarHostState.showSnackbar(
                            context.resources.getQuantityString(R.plurals.track_snackbar_trimmed, removed, removed)
                        )
                    }
                }) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showTrimDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun StatCol(label: String, value: String) {
    Column {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    }
}
