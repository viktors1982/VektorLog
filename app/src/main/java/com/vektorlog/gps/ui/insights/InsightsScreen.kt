package com.vektorlog.gps.ui.insights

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
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Eco
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogContainer
import com.vektorlog.gps.data.model.PlaceCategory
import com.vektorlog.gps.data.model.TrackingProfile
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.domain.BatteryEfficiencyEngine
import com.vektorlog.gps.domain.CarbonMobilityEngine
import com.vektorlog.gps.domain.DiscoveredHotspot
import com.vektorlog.gps.domain.EddingtonEngine
import com.vektorlog.gps.domain.ExplorerTileEngine
import com.vektorlog.gps.domain.ExplorerTileSummary
import com.vektorlog.gps.domain.FogOfWarEngine
import com.vektorlog.gps.domain.FogOfWarStats
import com.vektorlog.gps.domain.GeoMath
import com.vektorlog.gps.domain.PrivacySecurityAuditEngine
import com.vektorlog.gps.domain.RacePredictorEngine
import com.vektorlog.gps.domain.SpatialDiscoveryEngine
import com.vektorlog.gps.domain.TemporalPatternEngine
import com.vektorlog.gps.domain.TrackAnalyticsEngine
import com.vektorlog.gps.domain.TrainingLoadEngine
import com.vektorlog.gps.ui.components.ActivityCalendarHeatmap
import com.vektorlog.gps.ui.components.DailyDistanceBarChart
import com.vektorlog.gps.ui.components.HourlyActivityHistogram
import com.vektorlog.gps.ui.components.TrainingLoadChart
import com.vektorlog.gps.ui.fogRankLabelRes
import com.vektorlog.gps.ui.labelRes
import com.vektorlog.gps.ui.localizedLabel
import com.vektorlog.gps.ui.theme.VektorColors
import com.vektorlog.gps.util.FormatUtils
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun InsightsScreen(
    container: VektorLogContainer,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = container.trackingRepository
    val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(VektorLogSettings())
    val tracks by repo.allTracksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val pointCoords by repo.allPointCoordsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val waypoints by repo.allWaypointsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val places by repo.allPlacesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val geoEvents by repo.recentGeofenceEventsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val telemetry by repo.liveTelemetry.collectAsStateWithLifecycle()

    val lifetime = remember(tracks) { TrackAnalyticsEngine.summarizeLifetime(tracks) }
    val trainingLoad = remember(tracks) { TrainingLoadEngine.summarize(tracks) }
    val eddington = remember(tracks, settings.unitSystem) { EddingtonEngine.compute(tracks, settings.unitSystem) }
    val temporal = remember(tracks) { TemporalPatternEngine.analyze(tracks) }
    val carbon = remember(tracks) { CarbonMobilityEngine.summarizeLifetime(tracks) }
    val batteryBenchmarks = remember(tracks) { BatteryEfficiencyEngine.benchmarkProfiles(tracks) }
    val securityAudit = remember(settings, places) { PrivacySecurityAuditEngine.audit(settings, places) }
    val careerRacePred = remember(tracks) { RacePredictorEngine.analyzeCareer(tracks) }

    val fog by produceState(
        initialValue = FogOfWarStats(FogOfWarEngine.DEFAULT_GRID_ZOOM, emptyList(), 0, 0.0, 1, 0f, "Scout"),
        pointCoords
    ) {
        value = withContext(Dispatchers.Default) { FogOfWarEngine.compute(pointCoords) }
    }
    val explorerTiles by produceState<ExplorerTileSummary?>(initialValue = null, pointCoords) {
        value = withContext(Dispatchers.Default) { ExplorerTileEngine.compute(pointCoords) }
    }
    val hotspots by produceState<List<DiscoveredHotspot>>(initialValue = emptyList(), tracks, pointCoords, places) {
        value = withContext(Dispatchers.Default) {
            SpatialDiscoveryEngine.discoverUnnamedHotspots(tracks, pointCoords, places)
        }
    }

    var showAddPlaceDialog by remember { mutableStateOf(false) }
    var newPlaceName by remember { mutableStateOf("") }
    var newPlaceCategory by remember { mutableStateOf(PlaceCategory.HOME) }
    var newPlaceLat by remember { mutableStateOf("") }
    var newPlaceLon by remember { mutableStateOf("") }
    var newPlaceRadius by remember { mutableFloatStateOf(150f) }
    var newPlacePrivacy by remember { mutableStateOf(true) }
    var newPlaceNotifyEnter by remember { mutableStateOf(true) }
    var newPlaceNotifyExit by remember { mutableStateOf(false) }
    var coordValidationError by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = stringResource(R.string.insights_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = VektorColors.Cyan
            )
        }

        // Lifetime Totals Hero Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        InsightStat(stringResource(R.string.insights_total_distance), FormatUtils.formatDistance(lifetime.totalDistanceMeters, settings.unitSystem))
                        InsightStat(stringResource(R.string.insights_moving_time), FormatUtils.formatDurationCompact(lifetime.totalMovingMs))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        InsightStat(stringResource(R.string.insights_tracks_pins), "${lifetime.totalTracks} / ${waypoints.size}")
                        InsightStat(stringResource(R.string.insights_total_climb), "+${FormatUtils.formatAltitude(lifetime.totalElevationGainM, settings.unitSystem)}")
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        InsightStat(stringResource(R.string.insights_current_streak), stringResource(R.string.days_short_fmt, lifetime.currentStreakDays))
                        InsightStat(stringResource(R.string.insights_best_streak), stringResource(R.string.days_short_fmt, lifetime.longestStreakDays))
                    }
                }
            }
        }

        // Security & Privacy Hardening Posture Audit Card (7-Point Score)
        item {
            val scoreColor = when {
                securityAudit.score >= 80 -> VektorColors.Emerald
                securityAudit.score >= 55 -> VektorColors.Amber
                else -> VektorColors.Coral
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, scoreColor.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Security, contentDescription = null, tint = scoreColor)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.insights_security_audit_title), fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = stringResource(
                                R.string.insights_security_score_fmt,
                                securityAudit.grade,
                                securityAudit.score
                            ),
                            fontWeight = FontWeight.Black,
                            color = scoreColor
                        )
                    }
                    LinearProgressIndicator(
                        progress = { (securityAudit.score / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = scoreColor
                    )
                    securityAudit.checks.forEach { chk ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (chk.passed) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (chk.passed) VektorColors.Emerald else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = stringResource(chk.id.labelRes()),
                                fontSize = 12.sp,
                                color = if (chk.passed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Career Running VDOT & Race Predictor Card
        if (careerRacePred.isValid) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, VektorColors.Cyan.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.AutoMirrored.Filled.DirectionsRun, contentDescription = null, tint = VektorColors.Cyan)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.insights_vdot_title), fontWeight = FontWeight.Bold)
                            }
                            Text(
                                text = String.format(Locale.US, "VDOT %.1f", careerRacePred.altitudeAdjustedVdot),
                                fontWeight = FontWeight.Black,
                                fontSize = 17.sp,
                                color = VektorColors.Cyan
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            careerRacePred.predictions.forEach { pred ->
                                InsightStat(pred.label, FormatUtils.formatDuration(pred.predictedTimeMs))
                            }
                        }
                        Text(
                            text = stringResource(
                                R.string.track_vdot_paces_fmt,
                                FormatUtils.formatPace(careerRacePred.trainingPaces.easySpeedMps, settings.unitSystem),
                                FormatUtils.formatPace(careerRacePred.trainingPaces.thresholdSpeedMps, settings.unitSystem),
                                FormatUtils.formatPace(careerRacePred.trainingPaces.intervalSpeedMps, settings.unitSystem)
                            ),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Fog of War Explorer Rank Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, VektorColors.Emerald.copy(alpha = 0.6f)),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Explore, contentDescription = null, tint = VektorColors.Emerald)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.insights_fog_rank), fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = stringResource(
                                R.string.fog_level_rank_fmt,
                                fog.explorerLevel,
                                stringResource(fogRankLabelRes(fog.rankTitleKey))
                            ),
                            color = VektorColors.Emerald,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    LinearProgressIndicator(
                        progress = { fog.levelProgress },
                        modifier = Modifier.fillMaxWidth(),
                        color = VektorColors.Emerald
                    )
                    Text(
                        text = pluralStringResource(
                            R.plurals.insights_fog_summary_fmt,
                            fog.uniqueCellCount,
                            fog.uniqueCellCount,
                            FormatUtils.formatAreaKm2(fog.exploredAreaKm2)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Training Load (CTL / ATL / TSB) & Gabbett ACWR Readiness Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.FitnessCenter, contentDescription = null, tint = VektorColors.Cyan)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.insights_load_title), fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = stringResource(trainingLoad.readiness.labelRes()),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = VektorColors.Emerald
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        InsightStat(stringResource(R.string.insights_load_ctl), String.format(Locale.US, "%.1f", trainingLoad.currentCtlFitness))
                        InsightStat(stringResource(R.string.insights_load_atl), String.format(Locale.US, "%.1f", trainingLoad.currentAtlFatigue))
                        InsightStat(stringResource(R.string.insights_load_tsb), String.format(Locale.US, "%+.1f", trainingLoad.currentTsbForm))
                    }
                    Text(
                        text = stringResource(
                            R.string.insights_load_acwr_fmt,
                            trainingLoad.acwrRatio,
                            trainingLoad.last7DaysLoad
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TrainingLoadChart(history = trainingLoad.history28Days)
                }
            }
        }

        // VeloViewer / StatsHunters / Squadrats Explorer Tiles (Z14 Max Square & Cluster)
        explorerTiles?.let { et ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, VektorColors.Amber.copy(alpha = 0.55f)),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.GridView, contentDescription = null, tint = VektorColors.Amber)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.insights_tiles_title), fontWeight = FontWeight.Bold)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            InsightStat(stringResource(R.string.insights_tiles_max_sq), "${et.maxSquareSize}×${et.maxSquareSize}")
                            InsightStat(stringResource(R.string.insights_tiles_cluster), "${et.maxClusterSize}")
                            InsightStat(stringResource(R.string.insights_tiles_z14), "${et.totalTilesZ14}")
                            InsightStat(stringResource(R.string.insights_tiles_z17), "${et.squadratinhosZ17}")
                        }
                        et.nextExpansionHint?.let { hint ->
                            Text(
                                text = stringResource(
                                    R.string.insights_tiles_hint_fmt,
                                    FormatUtils.formatDistance(hint.distanceFromCenterM, settings.unitSystem),
                                    GeoMath.cardinalDirection(hint.bearingDeg),
                                    hint.bearingDeg.toInt()
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = VektorColors.Amber
                            )
                        }
                    }
                }
            }
        }

        // Sir Arthur Eddington Number (E-Score) Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.insights_eddington_title), fontWeight = FontWeight.Bold)
                        Text(
                            text = stringResource(
                                R.string.insights_eddington_val_fmt,
                                eddington.eddingtonNumber,
                                eddington.unitLabel
                            ),
                            fontWeight = FontWeight.Black,
                            fontSize = 18.sp,
                            color = VektorColors.Amber
                        )
                    }
                    val nextE = eddington.eddingtonNumber + 1
                    LinearProgressIndicator(
                        progress = { (eddington.qualifyingDaysForNext.toFloat() / nextE.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = VektorColors.Amber
                    )
                    Text(
                        text = pluralStringResource(
                            R.plurals.insights_eddington_next_fmt,
                            eddington.daysNeededForNext,
                            eddington.daysNeededForNext,
                            nextE,
                            eddington.unitLabel
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 90-Day Consistency Calendar Heatmap & 24h Circadian Rhythm
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CalendarMonth, contentDescription = null, tint = VektorColors.Emerald)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.insights_calendar_title), fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = if (temporal.peakHourOfDay != null) {
                            pluralStringResource(
                                R.plurals.insights_calendar_meta_fmt,
                                temporal.activeDaysIn91,
                                temporal.activeDaysIn91,
                                temporal.peakHourOfDay
                            )
                        } else {
                            pluralStringResource(
                                R.plurals.insights_calendar_meta_no_peak_fmt,
                                temporal.activeDaysIn91,
                                temporal.activeDaysIn91
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    ActivityCalendarHeatmap(days = temporal.calendar91Days)
                    HourlyActivityHistogram(hourlyCounts = temporal.hourlyActivityCounts)
                }
            }
        }

        // Carbon Footprint & Active Mobility Offset Ledger
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, VektorColors.Emerald.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Eco, contentDescription = null, tint = VektorColors.Emerald)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.insights_carbon_title), fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = stringResource(
                            R.string.insights_carbon_saved_fmt,
                            carbon.totalSavedCo2Kg,
                            carbon.equivalentTreesPerYear
                        ),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VektorColors.Emerald
                    )
                    Text(
                        text = stringResource(R.string.insights_carbon_emitted_fmt, carbon.totalEmittedCo2Kg),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.insights_carbon_active_fmt, carbon.activeMobilitySharePct.toInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = VektorColors.Cyan
                    )
                    LinearProgressIndicator(
                        progress = { (carbon.activeMobilitySharePct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = VektorColors.Emerald
                    )
                }
            }
        }

        // Profile Battery Efficiency Benchmark
        if (batteryBenchmarks.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.BatteryChargingFull, contentDescription = null, tint = VektorColors.Emerald)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.insights_battery_title), fontWeight = FontWeight.Bold)
                        }
                        batteryBenchmarks.forEach { b ->
                            val profileLabel = TrackingProfile.entries
                                .firstOrNull { it.name == b.profileName }
                                ?.localizedLabel()
                                ?: b.profileName
                            Text(
                                text = stringResource(
                                    R.string.insights_battery_row_fmt,
                                    profileLabel,
                                    b.sampleTracks,
                                    b.avgDrainPctPerHour,
                                    b.estimatedFullChargeHours
                                ),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Auto-Discovered Dwell Hotspots (DBSCAN) with 1-tap Save
        if (hotspots.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, VektorColors.Violet.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = VektorColors.Violet)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.insights_hotspots_title), fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = stringResource(R.string.insights_hotspots_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        hotspots.forEachIndexed { idx, spot ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = GeoMath.formatCoordinate(spot.latitude, spot.longitude, settings.coordinateFormat),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = VektorColors.Cyan
                                    )
                                    Text(
                                        text = pluralStringResource(
                                            R.plurals.insights_hotspot_visits_fmt,
                                            spot.visitCount,
                                            spot.visitCount,
                                            spot.radiusMeters.toInt()
                                        ),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(onClick = {
                                    newPlaceName = context.getString(R.string.insights_hotspot_saved_name_fmt, idx + 1)
                                    newPlaceCategory = PlaceCategory.FAVORITE
                                    newPlaceLat = String.format(Locale.US, "%.6f", spot.latitude)
                                    newPlaceLon = String.format(Locale.US, "%.6f", spot.longitude)
                                    newPlaceRadius = spot.radiusMeters
                                    newPlacePrivacy = false
                                    coordValidationError = false
                                    showAddPlaceDialog = true
                                }) {
                                    Text(stringResource(R.string.insights_hotspot_save_btn), fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 7-Day Activity Bar Chart
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.insights_last_7_days), fontWeight = FontWeight.Bold)
                    DailyDistanceBarChart(bars = lifetime.last7Days)
                }
            }
        }

        // Transport Mode Breakdown
        if (lifetime.modeBreakdown.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.insights_mode_breakdown), fontWeight = FontWeight.Bold)
                        lifetime.modeBreakdown.forEach { mb ->
                            val c = VektorColors.forTransportMode(mb.mode)
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("${stringResource(mb.mode.labelRes())} (${mb.trackCount})", fontSize = 13.sp, color = c, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${FormatUtils.formatDistance(mb.distanceMeters, settings.unitSystem)} (${(mb.shareFraction * 100).toInt()}%)",
                                        fontSize = 12.sp
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { mb.shareFraction },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = c
                                )
                            }
                        }
                    }
                }
            }
        }

        // Personal Records Showcase
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.EmojiEvents, contentDescription = null, tint = VektorColors.Amber)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.insights_records), fontWeight = FontWeight.Bold)
                    }
                    RecordRow(stringResource(R.string.insights_record_longest_trip), FormatUtils.formatDistance(lifetime.longestTrackMeters, settings.unitSystem))
                    RecordRow(stringResource(R.string.insights_record_top_speed), FormatUtils.formatSpeed(lifetime.maxSpeedMps, settings.unitSystem))
                    RecordRow(
                        stringResource(R.string.insights_record_highest_peak),
                        lifetime.highestAltitudeM?.let { FormatUtils.formatAltitude(it, settings.unitSystem) } ?: "—"
                    )
                    RecordRow(stringResource(R.string.insights_record_biggest_climb), "+${FormatUtils.formatAltitude(lifetime.biggestClimbMeters, settings.unitSystem)}")
                }
            }
        }

        // Saved Places & Privacy Zones Manager
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.insights_places_title), fontWeight = FontWeight.Bold)
                        OutlinedButton(onClick = {
                            newPlaceName = ""
                            newPlaceCategory = PlaceCategory.HOME
                            newPlaceLat = if (telemetry.hasFix) String.format(Locale.US, "%.6f", telemetry.latitude) else "56.949600"
                            newPlaceLon = if (telemetry.hasFix) String.format(Locale.US, "%.6f", telemetry.longitude) else "24.105200"
                            newPlaceRadius = 150f
                            newPlacePrivacy = true
                            coordValidationError = false
                            showAddPlaceDialog = true
                        }) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.insights_add_place), fontSize = 12.sp)
                        }
                    }

                    if (places.isEmpty()) {
                        Text(
                            text = stringResource(R.string.insights_places_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        places.forEach { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(
                                        imageVector = if (pl.isPrivacyZone) Icons.Default.Shield else Icons.Default.Place,
                                        contentDescription = null,
                                        tint = if (pl.isPrivacyZone) VektorColors.Coral else VektorColors.Violet
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text(pl.name, fontWeight = FontWeight.SemiBold)
                                        val typeLabel = if (pl.isPrivacyZone) {
                                            stringResource(R.string.place_privacy_zone_short)
                                        } else {
                                            stringResource(pl.category.labelRes())
                                        }
                                        Text(
                                            text = pluralStringResource(
                                                R.plurals.insights_place_meta_fmt,
                                                pl.visitCount,
                                                pl.radiusMeters.toInt(),
                                                typeLabel,
                                                pl.visitCount
                                            ),
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                IconButton(onClick = { scope.launch { repo.deleteSavedPlace(pl.id) } }) {
                                    Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.action_delete), tint = VektorColors.Coral)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Geofence Event Log
        if (geoEvents.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.insights_geofence_log), fontWeight = FontWeight.Bold)
                        geoEvents.take(12).forEach { ev ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("${ev.placeName} • ${stringResource(ev.eventType.labelRes())}", fontSize = 12.sp)
                                Text(
                                    FormatUtils.formatDateTime(ev.timestampMs),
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

    if (showAddPlaceDialog) {
        AlertDialog(
            onDismissRequest = { showAddPlaceDialog = false },
            title = { Text(stringResource(R.string.insights_add_place)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newPlaceName,
                        onValueChange = { newPlaceName = it },
                        label = { Text(stringResource(R.string.place_name_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PlaceCategory.entries.forEach { cat ->
                            FilterChip(
                                selected = newPlaceCategory == cat,
                                onClick = { newPlaceCategory = cat },
                                label = { Text(stringResource(cat.labelRes()), fontSize = 10.sp) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = newPlaceLat,
                            onValueChange = {
                                newPlaceLat = it
                                coordValidationError = false
                            },
                            label = { Text(stringResource(R.string.place_lat_label)) },
                            isError = coordValidationError,
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = newPlaceLon,
                            onValueChange = {
                                newPlaceLon = it
                                coordValidationError = false
                            },
                            label = { Text(stringResource(R.string.place_lon_label)) },
                            isError = coordValidationError,
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (coordValidationError) {
                        Text(
                            text = stringResource(R.string.place_invalid_coords),
                            color = VektorColors.Coral,
                            fontSize = 11.sp
                        )
                    }
                    Text(stringResource(R.string.place_radius_fmt, newPlaceRadius.toInt()), fontSize = 12.sp)
                    Slider(value = newPlaceRadius, onValueChange = { newPlaceRadius = it }, valueRange = 50f..2000f)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = newPlacePrivacy, onCheckedChange = { newPlacePrivacy = it })
                        Text(stringResource(R.string.place_privacy_zone), fontSize = 12.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = newPlaceNotifyEnter, onCheckedChange = { newPlaceNotifyEnter = it })
                        Text(stringResource(R.string.place_notify_enter), fontSize = 12.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = newPlaceNotifyExit, onCheckedChange = { newPlaceNotifyExit = it })
                        Text(stringResource(R.string.place_notify_exit), fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val lat = newPlaceLat.trim().replace(',', '.').toDoubleOrNull()
                    val lon = newPlaceLon.trim().replace(',', '.').toDoubleOrNull()
                    if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                        coordValidationError = true
                        return@TextButton
                    }
                    val fallbackPlaceName = newPlaceCategory.localizedLabel(context)
                    scope.launch {
                        repo.addSavedPlace(
                            name = newPlaceName.ifBlank { fallbackPlaceName },
                            category = newPlaceCategory,
                            latitude = lat,
                            longitude = lon,
                            radiusMeters = newPlaceRadius,
                            isPrivacyZone = newPlacePrivacy,
                            notifyOnEnter = newPlaceNotifyEnter,
                            notifyOnExit = newPlaceNotifyExit
                        )
                    }
                    showAddPlaceDialog = false
                }) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddPlaceDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun InsightStat(label: String, value: String) {
    Column {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = VektorColors.Cyan)
    }
}

@Composable
private fun RecordRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
    }
}
