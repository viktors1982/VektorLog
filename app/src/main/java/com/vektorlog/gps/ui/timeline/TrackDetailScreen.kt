package com.vektorlog.gps.ui.timeline

import android.content.Intent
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlin.math.abs
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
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
import com.vektorlog.gps.domain.GeoMath
import com.vektorlog.gps.domain.GeoPoint
import com.vektorlog.gps.domain.TrackAnalyticsEngine
import com.vektorlog.gps.ui.components.GradeDistributionBar
import com.vektorlog.gps.ui.components.MapViewportState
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackDetailScreen(
    container: VektorLogContainer,
    trackId: Long,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val repo = container.trackingRepository

    val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(VektorLogSettings())
    val track by remember(trackId) { repo.observeTrack(trackId) }.collectAsStateWithLifecycle(initialValue = null)
    val points by remember(trackId) { repo.observePointsForTrack(trackId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val waypoints by remember(trackId) { repo.observeWaypointsForTrack(trackId) }.collectAsStateWithLifecycle(initialValue = emptyList())

    val analytics = remember(track, points, settings.unitSystem) {
        TrackAnalyticsEngine.analyzeTrack(track, points, settings.unitSystem)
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
