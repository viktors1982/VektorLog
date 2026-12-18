package com.vektorlog.gps.ui.timeline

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogContainer
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.model.TransportMode
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.domain.TimelineSegment
import com.vektorlog.gps.domain.TimelineSegmentationEngine
import com.vektorlog.gps.ui.labelRes
import com.vektorlog.gps.ui.theme.VektorColors
import com.vektorlog.gps.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun TimelineScreen(
    container: VektorLogContainer,
    onOpenTrack: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = container.trackingRepository
    val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(VektorLogSettings())
    val allTracks by repo.allTracksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val savedPlaces by repo.allPlacesFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Daily Timeline, 1 = All Tracks
    var selectedDate by remember { mutableStateOf(LocalDate.now()) }
    var searchQuery by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf<TransportMode?>(null) }
    var mergeSelection by remember { mutableStateOf(setOf<Long>()) }

    val zone = ZoneId.systemDefault()
    val dayStartMs = remember(selectedDate) { selectedDate.atStartOfDay(zone).toInstant().toEpochMilli() }
    val dayEndMs = remember(selectedDate) { selectedDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() }

    val dayPoints by remember(dayStartMs, dayEndMs) {
        repo.observePointsInRange(dayStartMs, dayEndMs)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val dailySegments by produceState(
        initialValue = emptyList<TimelineSegment>(),
        dayPoints,
        savedPlaces
    ) {
        value = withContext(Dispatchers.Default) {
            TimelineSegmentationEngine.segment(dayPoints, savedPlaces)
        }
    }

    val filteredTracks = remember(allTracks, searchQuery, filterMode) {
        allTracks.filter { track ->
            val modeOk = filterMode == null || track.transportMode == filterMode
            val q = searchQuery.trim()
            val queryOk = q.isEmpty() ||
                track.name.contains(q, ignoreCase = true) ||
                track.notes.contains(q, ignoreCase = true) ||
                track.tags.contains(q, ignoreCase = true)
            modeOk && queryOk
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text(stringResource(R.string.timeline_tab_daily)) }
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("${stringResource(R.string.timeline_tab_tracks)} (${allTracks.size})") }
            )
        }

        if (selectedTab == 0) {
            // Daily Semantic Timeline (Trips & Stays)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = { selectedDate = selectedDate.minusDays(1) }) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = stringResource(R.string.timeline_prev_day))
                }
                Text(
                    text = selectedDate.format(DateTimeFormatter.ofPattern("EEE, MMM dd, yyyy")),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = VektorColors.Cyan
                )
                IconButton(
                    onClick = { if (selectedDate < LocalDate.now()) selectedDate = selectedDate.plusDays(1) },
                    enabled = selectedDate < LocalDate.now()
                ) {
                    Icon(Icons.Default.ChevronRight, contentDescription = stringResource(R.string.timeline_next_day))
                }
            }

            if (dailySegments.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.timeline_empty_day),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(dailySegments) { seg ->
                        when (seg) {
                            is TimelineSegment.Stay -> StaySegmentCard(seg)
                            is TimelineSegment.Trip -> TripSegmentCard(
                                trip = seg,
                                unitSystem = settings.unitSystem,
                                onClick = { seg.trackIds.firstOrNull()?.let(onOpenTrack) }
                            )
                        }
                    }
                }
            }
        } else {
            // All Tracks with Search, Mode Filter, and Multi-Select Merge
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.timeline_search_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = filterMode == null,
                        onClick = { filterMode = null },
                        label = { Text(stringResource(R.string.timeline_filter_all), fontSize = 11.sp) }
                    )
                    listOf(
                        TransportMode.WALKING,
                        TransportMode.RUNNING,
                        TransportMode.CYCLING,
                        TransportMode.DRIVING,
                        TransportMode.TRANSIT,
                        TransportMode.FLIGHT
                    ).forEach { m ->
                        FilterChip(
                            selected = filterMode == m,
                            onClick = { filterMode = if (filterMode == m) null else m },
                            label = { Text(stringResource(m.labelRes()), fontSize = 11.sp) }
                        )
                    }
                }

                if (mergeSelection.size >= 2) {
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = {
                            val ids = mergeSelection.toList()
                            mergeSelection = emptySet()
                            val defaultMergedName = context.getString(R.string.timeline_merged_track_default)
                            scope.launch {
                                val mergedId = repo.mergeTracks(ids, defaultMergedName)
                                if (mergedId != null) onOpenTrack(mergedId)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.AutoMirrored.Filled.MergeType, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.timeline_merge_selected, mergeSelection.size))
                    }
                }
            }

            if (filteredTracks.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.timeline_empty_tracks),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredTracks, key = { it.id }) { track ->
                        TrackListItemCard(
                            track = track,
                            unitSystem = settings.unitSystem,
                            selectedForMerge = track.id in mergeSelection,
                            onToggleMerge = {
                                mergeSelection = if (track.id in mergeSelection) {
                                    mergeSelection - track.id
                                } else {
                                    mergeSelection + track.id
                                }
                            },
                            onClick = { onOpenTrack(track.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StaySegmentCard(stay: TimelineSegment.Stay) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, VektorColors.Violet.copy(alpha = 0.55f)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Place, contentDescription = null, tint = VektorColors.Violet)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stay.matchedPlaceName ?: stringResource(R.string.timeline_stay_label),
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${FormatUtils.formatTime(stay.startTimeMs)} – ${FormatUtils.formatTime(stay.endTimeMs)} • " +
                        FormatUtils.formatDurationCompact(stay.durationMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = String.format(Locale.US, "%.5f, %.5f", stay.latitude, stay.longitude),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TripSegmentCard(
    trip: TimelineSegment.Trip,
    unitSystem: com.vektorlog.gps.data.model.UnitSystem,
    onClick: () -> Unit
) {
    val modeColor = VektorColors.forTransportMode(trip.transportMode)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, modeColor.copy(alpha = 0.5f)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Route, contentDescription = null, tint = modeColor)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(stringResource(trip.transportMode.labelRes()), fontWeight = FontWeight.Bold, color = modeColor)
                    Text(
                        text = FormatUtils.formatDistance(trip.distanceMeters, unitSystem),
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = stringResource(
                        R.string.timeline_trip_summary_fmt,
                        FormatUtils.formatTime(trip.startTimeMs),
                        FormatUtils.formatTime(trip.endTimeMs),
                        FormatUtils.formatDurationCompact(trip.durationMs),
                        FormatUtils.formatSpeed(trip.avgSpeedMps, unitSystem)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TrackListItemCard(
    track: TrackEntity,
    unitSystem: com.vektorlog.gps.data.model.UnitSystem,
    selectedForMerge: Boolean,
    onToggleMerge: () -> Unit,
    onClick: () -> Unit
) {
    val modeColor = VektorColors.forTransportMode(track.transportMode)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, if (selectedForMerge) VektorColors.Cyan else MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = selectedForMerge, onCheckedChange = { onToggleMerge() })
            Column(Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(track.name, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(
                        text = stringResource(track.transportMode.labelRes()),
                        color = modeColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = stringResource(
                        R.string.timeline_points_fmt,
                        FormatUtils.formatDateTime(track.startedAtMs),
                        track.pointCount
                    ),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = FormatUtils.formatDistance(track.distanceMeters, unitSystem),
                        fontWeight = FontWeight.SemiBold,
                        color = VektorColors.Cyan,
                        fontSize = 13.sp
                    )
                    Text(
                        text = FormatUtils.formatDuration(track.totalDurationMs),
                        fontSize = 13.sp
                    )
                    Text(
                        text = FormatUtils.formatSpeed(track.avgSpeedMps, unitSystem),
                        fontSize = 13.sp,
                        color = VektorColors.Emerald
                    )
                }
            }
        }
    }
}
