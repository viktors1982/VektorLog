package com.vektorlog.gps.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.mutableStateOf
import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.local.WaypointEntity
import com.vektorlog.gps.data.model.MapOverlayMode
import com.vektorlog.gps.data.model.MapStyleMode
import com.vektorlog.gps.data.model.TrackColorMode
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.domain.ExplorerTileSummary
import com.vektorlog.gps.domain.FogOfWarStats
import com.vektorlog.gps.domain.GeoMath
import com.vektorlog.gps.domain.GeoPoint
import com.vektorlog.gps.domain.HeatmapResult
import com.vektorlog.gps.service.MapTileCacheManager
import com.vektorlog.gps.ui.theme.VektorColors
import com.vektorlog.gps.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

// Invert luminance + 180° hue rotation (W3C matrix) with cool OLED tint:
// turns bright OpenStreetMap tiles into crisp OLED Dark mode (blue water, dark green parks,
// readable light street names) with zero API keys required.
private val OLED_DARK_MAP_COLOR_FILTER = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            0.528f, -1.316f, -0.132f, 0f, 234.6f,
            -0.405f, -0.408f, -0.137f, 0f, 242.25f,
            -0.426f, -1.430f, 0.856f, 0f, 255.0f,
            0f, 0f, 0f, 1f, 0f
        )
    )
)

data class MapViewportState(
    val centerLat: Double = 56.9496, // Riga default center until first GPS fix
    val centerLon: Double = 24.1052,
    val zoom: Double = 13.5
)

/**
 * Interactive 60fps Jetpack Compose Slippy Web-Mercator Map Canvas.
 * Supports:
 * - Pinch-zoom, drag-pan, double-tap zoom
 * - 100% offline OLED Tactical Graticule mode
 * - Optional opt-in disk-cached OSM / CartoDB Dark / OpenTopoMap tile underlay
 * - Multi-metric color-coded polylines (Speed, Altitude, Grade, Mode, Accuracy, Solid)
 * - Density Heatmap overlay
 * - Fog of War exploration shroud + cleared world cells
 * - Waypoints, Saved Places, and Privacy Zone circles
 * - Live user fix + accuracy halo + Trip Playback chevron
 */
@Composable
fun VektorMapCanvas(
    viewport: MapViewportState,
    onViewportChange: (MapViewportState) -> Unit,
    trackSegments: List<List<TrackPointEntity>>,
    modifier: Modifier = Modifier,
    mapStyle: MapStyleMode = MapStyleMode.OFFLINE_TACTICAL,
    onlineTilesAllowed: Boolean = false,
    tileCacheManager: MapTileCacheManager? = null,
    overlayMode: MapOverlayMode = MapOverlayMode.TRACKS,
    colorMode: TrackColorMode = TrackColorMode.SPEED,
    heatmap: HeatmapResult? = null,
    fogStats: FogOfWarStats? = null,
    explorerTiles: ExplorerTileSummary? = null,
    ghostTrackPoints: List<TrackPointEntity> = emptyList(),
    ghostMarkerPosition: GeoPoint? = null,
    waypoints: List<WaypointEntity> = emptyList(),
    savedPlaces: List<SavedPlaceEntity> = emptyList(),
    showWaypoints: Boolean = true,
    showPlaces: Boolean = true,
    showPrivacyZones: Boolean = true,
    currentLocation: GeoPoint? = null,
    currentAccuracyM: Float = 0f,
    currentBearingDeg: Float = 0f,
    playbackPoint: TrackPointEntity? = null,
    playbackTrackUpToIndex: List<TrackPointEntity>? = null,
    unitSystem: UnitSystem = UnitSystem.METRIC,
    interactive: Boolean = true
) {
    var tileTrigger by remember { mutableIntStateOf(0) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current.density
    val tileBasePx = remember(density) { GeoMath.mapTileBasePx(density) }
    val latestViewport by rememberUpdatedState(viewport)
    val latestOnViewportChange by rememberUpdatedState(onViewportChange)
    val latestTileBasePx by rememberUpdatedState(tileBasePx)
    val maxStyleZoom = MapTileCacheManager.maxZoomFor(mapStyle)
    val tileZ = floor(viewport.zoom).toInt().coerceIn(2, maxStyleZoom)
    val tilesCountForFetch = 1 shl tileZ
    val centerTile = GeoMath.latLonToTile(viewport.centerLat, viewport.centerLon, tileZ)
    val worldPxForFetch = tileBasePx * 2.0.pow(viewport.zoom)
    val tileScalePxForFetch = worldPxForFetch / tilesCountForFetch.toDouble()
    val centerNormForFetch = GeoMath.latLonToNormalized(viewport.centerLat, viewport.centerLon)
    val centerWorldXForFetch = centerNormForFetch.x * worldPxForFetch
    val centerWorldYForFetch = centerNormForFetch.y * worldPxForFetch
    val effW = if (canvasSize.width > 0) canvasSize.width.toDouble() else 1080.0
    val effH = if (canvasSize.height > 0) canvasSize.height.toDouble() else 1920.0
    val fetchMinTx = (floor((centerWorldXForFetch - effW / 2.0) / tileScalePxForFetch).toInt() - 1)
        .coerceIn((centerTile.x - 5).coerceAtLeast(0), tilesCountForFetch - 1)
    val fetchMaxTx = (ceil((centerWorldXForFetch + effW / 2.0) / tileScalePxForFetch).toInt() + 1)
        .coerceIn(fetchMinTx, (centerTile.x + 5).coerceAtMost(tilesCountForFetch - 1))
    val fetchMinTy = (floor((centerWorldYForFetch - effH / 2.0) / tileScalePxForFetch).toInt() - 1)
        .coerceIn((centerTile.y - 6).coerceAtLeast(0), tilesCountForFetch - 1)
    val fetchMaxTy = (ceil((centerWorldYForFetch + effH / 2.0) / tileScalePxForFetch).toInt() + 1)
        .coerceIn(fetchMinTy, (centerTile.y + 6).coerceAtMost(tilesCountForFetch - 1))

    // Pre-fetch every visible slippy tile (plus 1-tile edge margin), ordered center-out and keyed
    // by integer tile bounds so smooth sub-tile panning never cancels in-flight downloads.
    LaunchedEffect(
        mapStyle,
        onlineTilesAllowed,
        tileZ,
        fetchMinTx,
        fetchMaxTx,
        fetchMinTy,
        fetchMaxTy
    ) {
        if (tileCacheManager != null && mapStyle.requiresNetwork) {
            val missingTiles = buildList {
                for (tx in fetchMinTx..fetchMaxTx) {
                    for (ty in fetchMinTy..fetchMaxTy) {
                        if (tileCacheManager.getCachedInMemory(mapStyle, tileZ, tx, ty) == null) {
                            add(tx to ty)
                        }
                    }
                }
            }.sortedBy { (tx, ty) ->
                val dx = tx - centerTile.x
                val dy = ty - centerTile.y
                dx * dx + dy * dy
            }

            for ((tx, ty) in missingTiles) {
                launch(Dispatchers.IO) {
                    val bmp = tileCacheManager.loadTile(
                        style = mapStyle,
                        z = tileZ,
                        x = tx,
                        y = ty,
                        allowNetworkFetch = onlineTilesAllowed
                    )
                    if (bmp != null) {
                        withContext(Dispatchers.Main) {
                            tileTrigger++
                        }
                    }
                }
            }
        }
    }

    val allAltitudes = remember(trackSegments) {
        val list = trackSegments.flatten()
        val minA = list.minOfOrNull { it.altitudeM } ?: 0.0
        val maxA = list.maxOfOrNull { it.altitudeM } ?: 100.0
        minA to maxA
    }

    val bgColor = when (mapStyle) {
        MapStyleMode.OSM_STANDARD, MapStyleMode.OPEN_TOPO -> Color(0xFF161E26)
        else -> Color(0xFF04080D)
    }
    val tileColorFilter = if (mapStyle == MapStyleMode.CARTO_DARK) OLED_DARK_MAP_COLOR_FILTER else null

    Box(modifier = modifier.background(bgColor)) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { canvasSize = it }
                .then(
                    if (interactive) {
                        Modifier
                            .pointerInput(Unit) {
                                detectTransformGestures { centroid, pan, zoomChange, _ ->
                                    val vp = latestViewport
                                    val basePx = latestTileBasePx
                                    val oldWorldPx = basePx * 2.0.pow(vp.zoom)
                                    val newZoom = (vp.zoom + ln(zoomChange.toDouble().coerceAtLeast(1e-3)) / ln(2.0))
                                        .coerceIn(2.0, 19.5)
                                    val newWorldPx = basePx * 2.0.pow(newZoom)

                                    val centerNorm = GeoMath.latLonToNormalized(vp.centerLat, vp.centerLon)
                                    val dxFromCenter = centroid.x - size.width / 2.0
                                    val dyFromCenter = centroid.y - size.height / 2.0

                                    // Anchor zoom around pinch centroid and apply pan delta
                                    val anchorNx = centerNorm.x + dxFromCenter / oldWorldPx
                                    val anchorNy = centerNorm.y + dyFromCenter / oldWorldPx
                                    val newNx = (anchorNx - (dxFromCenter + pan.x) / newWorldPx).coerceIn(0.0, 1.0)
                                    val newNy = (anchorNy - (dyFromCenter + pan.y) / newWorldPx).coerceIn(0.0, 1.0)
                                    val newCenter = GeoMath.normalizedToLatLon(newNx, newNy)
                                    latestOnViewportChange(
                                        MapViewportState(
                                            centerLat = newCenter.latitude,
                                            centerLon = newCenter.longitude,
                                            zoom = newZoom
                                        )
                                    )
                                }
                            }
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onDoubleTap = { tapOffset ->
                                        val vp = latestViewport
                                        val basePx = latestTileBasePx
                                        val oldWorldPx = basePx * 2.0.pow(vp.zoom)
                                        val newZoom = (vp.zoom + 1.25).coerceAtMost(19.5)
                                        val newWorldPx = basePx * 2.0.pow(newZoom)
                                        val centerNorm = GeoMath.latLonToNormalized(vp.centerLat, vp.centerLon)
                                        val dx = tapOffset.x - size.width / 2.0
                                        val dy = tapOffset.y - size.height / 2.0
                                        val tapNx = centerNorm.x + dx / oldWorldPx
                                        val tapNy = centerNorm.y + dy / oldWorldPx
                                        val newNx = (tapNx - dx / newWorldPx).coerceIn(0.0, 1.0)
                                        val newNy = (tapNy - dy / newWorldPx).coerceIn(0.0, 1.0)
                                        val newCenter = GeoMath.normalizedToLatLon(newNx, newNy)
                                        latestOnViewportChange(
                                            MapViewportState(
                                                centerLat = newCenter.latitude,
                                                centerLon = newCenter.longitude,
                                                zoom = newZoom
                                            )
                                        )
                                    }
                                )
                            }
                    } else {
                        Modifier
                    }
                )
        ) {
            // Observe tileTrigger so Canvas redraws as cached tiles arrive
            @Suppress("UNUSED_VARIABLE")
            val redrawTick = tileTrigger

            val w = size.width
            val h = size.height
            if (w <= 1f || h <= 1f) return@Canvas

            val worldPx = tileBasePx * 2.0.pow(viewport.zoom)
            val centerNorm = GeoMath.latLonToNormalized(viewport.centerLat, viewport.centerLon)
            val centerWorldX = centerNorm.x * worldPx
            val centerWorldY = centerNorm.y * worldPx

            fun toScreen(lat: Double, lon: Double): Offset {
                val n = GeoMath.latLonToNormalized(lat, lon)
                val sx = (n.x * worldPx - centerWorldX + w / 2.0).toFloat()
                val sy = (n.y * worldPx - centerWorldY + h / 2.0).toFloat()
                return Offset(sx, sy)
            }

            fun normToScreen(nx: Double, ny: Double): Offset {
                val sx = (nx * worldPx - centerWorldX + w / 2.0).toFloat()
                val sy = (ny * worldPx - centerWorldY + h / 2.0).toFloat()
                return Offset(sx, sy)
            }

            // 1. Optional Cached Slippy Map Tiles Underlay (with instant parent-tile placeholders)
            if (tileCacheManager != null && mapStyle.requiresNetwork) {
                val tilesCount = 1 shl tileZ
                val tileScalePx = worldPx / tilesCount.toDouble()
                val leftWorld = centerWorldX - w / 2.0
                val topWorld = centerWorldY - h / 2.0
                val minTx = floor(leftWorld / tileScalePx).toInt().coerceIn(0, tilesCount - 1)
                val maxTx = ceil((leftWorld + w) / tileScalePx).toInt().coerceIn(0, tilesCount - 1)
                val minTy = floor(topWorld / tileScalePx).toInt().coerceIn(0, tilesCount - 1)
                val maxTy = ceil((topWorld + h) / tileScalePx).toInt().coerceIn(0, tilesCount - 1)

                for (tx in minTx..maxTx) {
                    for (ty in minTy..maxTy) {
                        val sx = (tx * tileScalePx - leftWorld).roundToInt()
                        val sy = (ty * tileScalePx - topWorld).roundToInt()
                        val tileDrawSize = ceil(tileScalePx).toInt() + 1
                        val bmp: Bitmap? = tileCacheManager.getCachedInMemory(mapStyle, tileZ, tx, ty)
                        if (bmp != null && !bmp.isRecycled) {
                            drawImage(
                                image = bmp.asImageBitmap(),
                                dstOffset = IntOffset(sx, sy),
                                dstSize = IntSize(tileDrawSize, tileDrawSize),
                                colorFilter = tileColorFilter
                            )
                        } else {
                            val fallback = tileCacheManager.findParentCachedTile(mapStyle, tileZ, tx, ty)
                            if (fallback != null && !fallback.bitmap.isRecycled) {
                                drawImage(
                                    image = fallback.bitmap.asImageBitmap(),
                                    srcOffset = IntOffset(fallback.srcOffsetX, fallback.srcOffsetY),
                                    srcSize = IntSize(fallback.srcWidth, fallback.srcHeight),
                                    dstOffset = IntOffset(sx, sy),
                                    dstSize = IntSize(tileDrawSize, tileDrawSize),
                                    colorFilter = tileColorFilter
                                )
                            }
                        }
                    }
                }
            }

            // 2. Tactical Vector Graticule (drawn in Offline mode; online maps stay clean and legible)
            if (mapStyle == MapStyleMode.OFFLINE_TACTICAL) {
                val gridStepPx = 96f
                val gridColor = VektorColors.Cyan.copy(alpha = 0.24f)
                var gx = ((-(centerWorldX % gridStepPx)).toFloat() + gridStepPx) % gridStepPx
                while (gx < w) {
                    drawLine(gridColor, Offset(gx, 0f), Offset(gx, h), strokeWidth = 1f)
                    gx += gridStepPx
                }
                var gy = ((-(centerWorldY % gridStepPx)).toFloat() + gridStepPx) % gridStepPx
                while (gy < h) {
                    drawLine(gridColor, Offset(0f, gy), Offset(w, gy), strokeWidth = 1f)
                    gy += gridStepPx
                }
            }

            // 3. Saved Places & Privacy Zone Circles
            if (showPlaces || showPrivacyZones) {
                val mpp = GeoMath.metersPerPixel(viewport.centerLat, viewport.zoom, tileBasePx)
                for (place in savedPlaces) {
                    if (place.isPrivacyZone && !showPrivacyZones) continue
                    if (!place.isPrivacyZone && !showPlaces) continue
                    val pos = toScreen(place.latitude, place.longitude)
                    if (pos.x < -300f || pos.x > w + 300f || pos.y < -300f || pos.y > h + 300f) continue
                    val radiusPx = (place.radiusMeters / mpp).toFloat().coerceIn(8f, 400f)
                    val zoneColor = if (place.isPrivacyZone) VektorColors.Coral else VektorColors.Violet
                    drawCircle(
                        color = zoneColor.copy(alpha = 0.14f),
                        radius = radiusPx,
                        center = pos
                    )
                    drawCircle(
                        color = zoneColor.copy(alpha = 0.65f),
                        radius = radiusPx,
                        center = pos,
                        style = Stroke(width = 2f)
                    )
                    drawCircle(color = zoneColor, radius = 5f, center = pos)
                }
            }

            // 4. Overlay Mode: TRACKS / HEATMAP / FOG_OF_WAR
            when (overlayMode) {
                MapOverlayMode.TRACKS -> {
                    val (minAlt, maxAlt) = allAltitudes
                    for (pts in trackSegments) {
                        if (pts.size < 2) continue
                        // Draw glowing underlay (always include final point so end marker stays attached)
                        val glowPath = Path()
                        var started = false
                        val step = (pts.size / 1500).coerceAtLeast(1)
                        var idx = 0
                        while (idx < pts.size) {
                            val pt = pts[idx]
                            val p = toScreen(pt.latitude, pt.longitude)
                            if (!started) {
                                glowPath.moveTo(p.x, p.y)
                                started = true
                            } else {
                                glowPath.lineTo(p.x, p.y)
                            }
                            idx = if (idx < pts.lastIndex && idx + step >= pts.size) pts.lastIndex else idx + step
                        }
                        drawPath(
                            path = glowPath,
                            color = VektorColors.Cyan.copy(alpha = 0.18f),
                            style = Stroke(width = 11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )

                        // Color-coded segments (always reaching final vertex)
                        var prev = toScreen(pts[0].latitude, pts[0].longitude)
                        idx = step.coerceAtMost(pts.lastIndex)
                        while (idx < pts.size) {
                            val pt = pts[idx]
                            val cur = toScreen(pt.latitude, pt.longitude)
                            val segColor = when (colorMode) {
                                TrackColorMode.SPEED -> VektorColors.speedGradientColor(pt.speedMps)
                                TrackColorMode.ALTITUDE -> VektorColors.altitudeGradientColor(pt.altitudeM, minAlt, maxAlt)
                                TrackColorMode.GRADE -> VektorColors.gradeGradientColor(pt.gradePercent)
                                TrackColorMode.MODE -> VektorColors.forTransportMode(pt.transportMode)
                                TrackColorMode.ACCURACY -> VektorColors.accuracyGradientColor(pt.accuracyM)
                                TrackColorMode.SOLID -> VektorColors.Cyan
                            }
                            drawLine(
                                color = segColor,
                                start = prev,
                                end = cur,
                                strokeWidth = 5f,
                                cap = StrokeCap.Round
                            )
                            prev = cur
                            idx = if (idx < pts.lastIndex && idx + step >= pts.size) pts.lastIndex else idx + step
                        }

                        // Start & end markers
                        val startOff = toScreen(pts.first().latitude, pts.first().longitude)
                        val endOff = toScreen(pts.last().latitude, pts.last().longitude)
                        drawCircle(VektorColors.Emerald, radius = 7f, center = startOff)
                        drawCircle(Color.White, radius = 3f, center = startOff)
                        drawCircle(VektorColors.Coral, radius = 7f, center = endOff)
                        drawCircle(Color.White, radius = 3f, center = endOff)
                    }
                }

                MapOverlayMode.HEATMAP -> {
                    val hm = heatmap
                    if (hm != null && hm.cells.isNotEmpty()) {
                        val gridDim = 1 shl hm.gridZoom
                        val cellPx = (worldPx / gridDim.toDouble()).toFloat().coerceIn(6f, 44f)
                        for (cell in hm.cells) {
                            val pos = normToScreen(cell.normalizedX, cell.normalizedY)
                            if (pos.x < -48f || pos.x > w + 48f || pos.y < -48f || pos.y > h + 48f) continue
                            val heatColor = when {
                                cell.intensity > 0.78f -> Color(0xFFFF4081)
                                cell.intensity > 0.55f -> Color(0xFFF59E0B)
                                cell.intensity > 0.32f -> Color(0xFF10B981)
                                else -> VektorColors.Cyan
                            }
                            drawCircle(
                                color = heatColor.copy(alpha = 0.22f + 0.55f * cell.intensity),
                                radius = cellPx * (0.9f + cell.intensity * 0.7f),
                                center = pos
                            )
                        }
                    }
                }

                MapOverlayMode.FOG_OF_WAR -> {
                    // Dark tactical fog shroud
                    drawRect(
                        color = Color(0xCC02060B),
                        topLeft = Offset.Zero,
                        size = Size(w, h)
                    )
                    val fog = fogStats
                    if (fog != null && fog.exploredCells.isNotEmpty()) {
                        val gridDim = 1 shl fog.gridZoom
                        val cellPx = (worldPx / gridDim.toDouble()).toFloat().coerceIn(5f, 52f)
                        for (cell in fog.exploredCells) {
                            val pos = normToScreen(cell.normalizedX, cell.normalizedY)
                            if (pos.x < -50f || pos.x > w + 50f || pos.y < -50f || pos.y > h + 50f) continue
                            // Glowing cleared exploration corridor
                            drawCircle(
                                color = VektorColors.Emerald.copy(alpha = 0.28f),
                                radius = cellPx * 1.15f,
                                center = pos
                            )
                            drawCircle(
                                color = VektorColors.Cyan.copy(alpha = 0.65f),
                                radius = cellPx * 0.55f,
                                center = pos
                            )
                        }
                    }
                }

                MapOverlayMode.EXPLORER_TILES -> {
                    val tileData = explorerTiles
                    if (tileData != null && tileData.tiles.isNotEmpty()) {
                        val gridDim = 1 shl tileData.tileZoom
                        val tilePx = (worldPx / gridDim.toDouble()).toFloat()
                        for (tile in tileData.tiles) {
                            val topLeft = normToScreen(tile.x / gridDim.toDouble(), tile.y / gridDim.toDouble())
                            if (topLeft.x + tilePx < -4f || topLeft.x > w + 4f || topLeft.y + tilePx < -4f || topLeft.y > h + 4f) {
                                continue
                            }
                            val fill = when {
                                tile.inMaxSquare -> VektorColors.Amber.copy(alpha = 0.34f)
                                tile.inMaxCluster -> VektorColors.Emerald.copy(alpha = 0.24f)
                                else -> VektorColors.Cyan.copy(alpha = 0.16f)
                            }
                            val stroke = when {
                                tile.inMaxSquare -> VektorColors.Amber.copy(alpha = 0.90f)
                                tile.inMaxCluster -> VektorColors.Emerald.copy(alpha = 0.65f)
                                else -> VektorColors.Cyan.copy(alpha = 0.45f)
                            }
                            val drawSz = tilePx.coerceAtLeast(2f)
                            drawRect(color = fill, topLeft = topLeft, size = Size(drawSz, drawSz))
                            if (drawSz >= 6f) {
                                drawRect(
                                    color = stroke,
                                    topLeft = topLeft,
                                    size = Size(drawSz, drawSz),
                                    style = Stroke(width = if (tile.inMaxSquare) 2.2f else 1f)
                                )
                            }
                        }
                        val ox = tileData.maxSquareOriginX
                        val oy = tileData.maxSquareOriginY
                        if (ox != null && oy != null && tileData.maxSquareSize > 0) {
                            val sqTopLeft = normToScreen(ox / gridDim.toDouble(), oy / gridDim.toDouble())
                            val sqSpan = tilePx * tileData.maxSquareSize
                            drawRect(
                                color = VektorColors.Amber,
                                topLeft = sqTopLeft,
                                size = Size(sqSpan, sqSpan),
                                style = Stroke(width = 4f)
                            )
                        }
                    }
                }
            }

            // 4b. Active Ghost / Reference Route dashed violet polyline & Virtual Ghost Pacer marker
            if (ghostTrackPoints.size >= 2) {
                val gPath = Path()
                val gStep = (ghostTrackPoints.size / 1200).coerceAtLeast(1)
                var gIdx = 0
                var gStarted = false
                while (gIdx < ghostTrackPoints.size) {
                    val gp = ghostTrackPoints[gIdx]
                    val o = toScreen(gp.latitude, gp.longitude)
                    if (!gStarted) {
                        gPath.moveTo(o.x, o.y)
                        gStarted = true
                    } else {
                        gPath.lineTo(o.x, o.y)
                    }
                    gIdx = if (gIdx < ghostTrackPoints.lastIndex && gIdx + gStep >= ghostTrackPoints.size) {
                        ghostTrackPoints.lastIndex
                    } else {
                        gIdx + gStep
                    }
                }
                drawPath(
                    path = gPath,
                    color = VektorColors.Violet.copy(alpha = 0.85f),
                    style = Stroke(
                        width = 5f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f), 0f)
                    )
                )
            }
            if (ghostMarkerPosition != null) {
                val gmOff = toScreen(ghostMarkerPosition.latitude, ghostMarkerPosition.longitude)
                drawCircle(VektorColors.Violet.copy(alpha = 0.30f), radius = 18f, center = gmOff)
                drawCircle(VektorColors.Violet, radius = 8f, center = gmOff)
                drawCircle(Color.White, radius = 3.5f, center = gmOff)
            }

            // 5. Playback Progress Highlight & Moving Heading Chevron
            if (playbackTrackUpToIndex != null && playbackTrackUpToIndex.size >= 2) {
                val pPath = Path()
                playbackTrackUpToIndex.forEachIndexed { idx, pt ->
                    val o = toScreen(pt.latitude, pt.longitude)
                    if (idx == 0) pPath.moveTo(o.x, o.y) else pPath.lineTo(o.x, o.y)
                }
                drawPath(
                    path = pPath,
                    color = VektorColors.Amber,
                    style = Stroke(width = 7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
            if (playbackPoint != null) {
                val pOff = toScreen(playbackPoint.latitude, playbackPoint.longitude)
                drawCircle(VektorColors.Amber.copy(alpha = 0.28f), radius = 26f, center = pOff)
                rotate(degrees = playbackPoint.bearingDeg, pivot = pOff) {
                    val chevron = Path().apply {
                        moveTo(pOff.x, pOff.y - 16f)
                        lineTo(pOff.x + 11f, pOff.y + 12f)
                        lineTo(pOff.x, pOff.y + 6f)
                        lineTo(pOff.x - 11f, pOff.y + 12f)
                        close()
                    }
                    drawPath(chevron, color = VektorColors.Amber)
                    drawPath(chevron, color = Color.White, style = Stroke(width = 2f))
                }
            }

            // 6. Geotagged Waypoints
            if (showWaypoints) {
                for (wpt in waypoints) {
                    val pos = toScreen(wpt.latitude, wpt.longitude)
                    if (pos.x < -30f || pos.x > w + 30f || pos.y < -30f || pos.y > h + 30f) continue
                    val pinColor = when (wpt.category) {
                        com.vektorlog.gps.data.model.WaypointCategory.PARKING -> VektorColors.Sky
                        com.vektorlog.gps.data.model.WaypointCategory.HAZARD -> VektorColors.Coral
                        com.vektorlog.gps.data.model.WaypointCategory.CAMP -> VektorColors.Emerald
                        else -> VektorColors.Amber
                    }
                    drawCircle(pinColor.copy(alpha = 0.25f), radius = 14f, center = pos)
                    drawCircle(pinColor, radius = 7f, center = pos)
                    drawCircle(Color.Black, radius = 2.5f, center = pos)
                }
            }

            // 7. Live User Fix Dot + Accuracy Halo
            if (currentLocation != null) {
                val locOff = toScreen(currentLocation.latitude, currentLocation.longitude)
                val mpp = GeoMath.metersPerPixel(currentLocation.latitude, viewport.zoom, tileBasePx)
                if (currentAccuracyM > 0f) {
                    val accR = (currentAccuracyM / mpp).toFloat().coerceIn(10f, 160f)
                    drawCircle(VektorColors.Cyan.copy(alpha = 0.14f), radius = accR, center = locOff)
                    drawCircle(
                        VektorColors.Cyan.copy(alpha = 0.45f),
                        radius = accR,
                        center = locOff,
                        style = Stroke(width = 1.5f)
                    )
                }
                rotate(degrees = currentBearingDeg, pivot = locOff) {
                    val cone = Path().apply {
                        moveTo(locOff.x, locOff.y - 20f)
                        lineTo(locOff.x + 8f, locOff.y - 4f)
                        lineTo(locOff.x - 8f, locOff.y - 4f)
                        close()
                    }
                    drawPath(cone, color = VektorColors.Cyan)
                }
                drawCircle(Color.White, radius = 9f, center = locOff)
                drawCircle(VektorColors.Cyan, radius = 6f, center = locOff)
            }
        }

        // Scale bar overlay (bottom-left) respecting user's UnitSystem & hi-DPI tile base
        val mpp = GeoMath.metersPerPixel(viewport.centerLat, viewport.zoom, tileBasePx)
        val scaleMeters = (mpp * (tileBasePx * 0.35)).coerceAtLeast(1.0)
        val scaleText = FormatUtils.formatDistance(scaleMeters, unitSystem)
        Text(
            text = "Z${String.format(Locale.US, "%.1f", viewport.zoom)} • $scaleText",
            color = Color(0xFFCCE6F4),
            fontSize = 10.sp,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp)
                .background(Color(0xAA040A12), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}
