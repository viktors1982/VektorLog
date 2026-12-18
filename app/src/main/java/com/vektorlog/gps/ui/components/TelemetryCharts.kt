package com.vektorlog.gps.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vektorlog.gps.R
import com.vektorlog.gps.domain.CalendarHeatmapDay
import com.vektorlog.gps.domain.ComparisonStationDelta
import com.vektorlog.gps.domain.DailyDistanceBar
import com.vektorlog.gps.domain.DailyLoadPoint
import com.vektorlog.gps.domain.FrictionSampleG
import com.vektorlog.gps.domain.GradeDistribution
import com.vektorlog.gps.domain.SpeedZoneBucket
import com.vektorlog.gps.ui.theme.VektorColors
import com.vektorlog.gps.util.FormatUtils
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

@Composable
fun TelemetryLineChart(
    values: List<Float>,
    lineColor: Color,
    minLabel: String,
    maxLabel: String,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(minLabel, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(maxLabel, fontSize = 11.sp, color = lineColor)
        }
        Spacer(Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
        ) {
            if (values.size < 2) return@Canvas
            val minV = values.minOrNull() ?: 0f
            val maxV = values.maxOrNull() ?: 1f
            val span = (maxV - minV).coerceAtLeast(0.001f)

            val step = (values.size / 180).coerceAtLeast(1)
            val sampled = ArrayList<Float>()
            var i = 0
            while (i < values.size) {
                sampled.add(values[i])
                i += step
            }
            if (sampled.size < 2) return@Canvas

            val path = Path()
            val fillPath = Path()
            val dx = size.width / (sampled.size - 1).toFloat()

            sampled.forEachIndexed { idx, v ->
                val x = idx * dx
                val norm = ((v - minV) / span).coerceIn(0f, 1f)
                val y = size.height - norm * (size.height - 12f) - 6f
                if (idx == 0) {
                    path.moveTo(x, y)
                    fillPath.moveTo(x, size.height)
                    fillPath.lineTo(x, y)
                } else {
                    path.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            fillPath.lineTo(size.width, size.height)
            fillPath.close()

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(lineColor.copy(alpha = 0.28f), Color.Transparent)
                )
            )
            drawPath(
                path = path,
                color = lineColor,
                style = Stroke(width = 3f, cap = StrokeCap.Round)
            )
        }
    }
}

@Composable
fun DailyDistanceBarChart(
    bars: List<DailyDistanceBar>,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        val maxDist = (bars.maxOfOrNull { it.distanceMeters } ?: 0.0).coerceAtLeast(1.0)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
        ) {
            if (bars.isEmpty()) return@Canvas
            val slot = size.width / bars.size
            val barW = slot * 0.56f
            bars.forEachIndexed { idx, bar ->
                val frac = (bar.distanceMeters / maxDist).toFloat().coerceIn(0.04f, 1f)
                val bh = if (bar.distanceMeters > 0) size.height * frac else 4f
                val x = idx * slot + (slot - barW) / 2f
                drawRoundRect(
                    color = if (bar.distanceMeters > 0) VektorColors.Cyan else Color(0xFF1F2D3A),
                    topLeft = Offset(x, size.height - bh),
                    size = Size(barW, bh),
                    cornerRadius = CornerRadius(8f, 8f)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceAround
        ) {
            bars.forEach { bar ->
                Text(
                    text = bar.date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()).take(3),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun GradeDistributionBar(
    dist: GradeDistribution,
    modifier: Modifier = Modifier
) {
    val segments = listOf(
        dist.steepDescentPct to Color(0xFF38BDF8),
        dist.descentPct to VektorColors.Cyan,
        dist.flatPct to VektorColors.Emerald,
        dist.climbPct to VektorColors.Amber,
        dist.steepClimbPct to VektorColors.Coral
    )
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(12.dp)
    ) {
        var cursorX = 0f
        for ((pct, color) in segments) {
            val w = size.width * (pct / 100f).coerceIn(0f, 1f)
            if (w > 0.5f) {
                drawRect(color = color, topLeft = Offset(cursorX, 0f), size = Size(w, size.height))
                cursorX += w
            }
        }
    }
}

@Composable
fun SpeedZonesBarChart(
    zones: List<SpeedZoneBucket>,
    modifier: Modifier = Modifier
) {
    val zoneColors = listOf(
        Color(0xFF38BDF8), // Z1 Recovery
        VektorColors.Emerald, // Z2 Endurance
        VektorColors.Cyan,    // Z3 Tempo
        VektorColors.Amber,   // Z4 Threshold
        VektorColors.Coral    // Z5 Peak
    )
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        zones.forEachIndexed { idx, bucket ->
            val col = zoneColors.getOrElse(idx) { VektorColors.Cyan }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.zone_label_fmt, bucket.zoneIndex),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = col,
                    modifier = Modifier.width(24.dp)
                )
                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        .height(10.dp)
                ) {
                    drawRoundRect(
                        color = Color(0xFF1A2633),
                        size = size,
                        cornerRadius = CornerRadius(5f, 5f)
                    )
                    val w = size.width * bucket.timeShareFraction.coerceIn(0f, 1f)
                    if (w > 1f) {
                        drawRoundRect(
                            color = col,
                            size = Size(w, size.height),
                            cornerRadius = CornerRadius(5f, 5f)
                        )
                    }
                }
                Text(
                    text = "${(bucket.timeShareFraction * 100f).toInt()}% • ${FormatUtils.formatDurationCompact(bucket.durationMs)}",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(74.dp)
                )
            }
        }
    }
}

/**
 * Motorsport-style G-G Friction Circle Canvas plotting lateral vs. longitudinal G forces
 * inside concentric 0.25G / 0.50G / 1.00G reference rings.
 */
@Composable
fun FrictionCircleChart(
    samples: List<FrictionSampleG>,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(136.dp)) {
        val r = min(size.width, size.height) / 2f - 6f
        val c = Offset(size.width / 2f, size.height / 2f)
        val ringColor = VektorColors.Cyan.copy(alpha = 0.22f)
        drawCircle(ringColor, radius = r, center = c, style = Stroke(1.4f))
        drawCircle(ringColor, radius = r * 0.5f, center = c, style = Stroke(1f))
        drawCircle(ringColor, radius = r * 0.25f, center = c, style = Stroke(1f))
        drawLine(ringColor, Offset(c.x - r, c.y), Offset(c.x + r, c.y), 1f)
        drawLine(ringColor, Offset(c.x, c.y - r), Offset(c.x, c.y + r), 1f)

        val maxScaleG = 1.0f
        for (s in samples) {
            val nx = (s.lateralG / maxScaleG).coerceIn(-1f, 1f)
            val ny = (-s.longitudinalG / maxScaleG).coerceIn(-1f, 1f) // +accel UP, -brake DOWN
            val gMag = sqrt(s.lateralG * s.lateralG + s.longitudinalG * s.longitudinalG)
            val dotColor = when {
                gMag >= 0.45f -> VektorColors.Coral
                gMag >= 0.25f -> VektorColors.Amber
                else -> VektorColors.Emerald
            }
            drawCircle(
                color = dotColor.copy(alpha = 0.72f),
                radius = 3.2f,
                center = Offset(c.x + nx * r, c.y + ny * r)
            )
        }
    }
}

/**
 * 28-day CTL (Fitness cyan) vs ATL (Fatigue amber) dual-line Banister training load chart.
 */
@Composable
fun TrainingLoadChart(
    history: List<DailyLoadPoint>,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
    ) {
        if (history.size < 2) return@Canvas
        val maxVal = history.maxOf { maxOf(it.ctlFitness, it.atlFatigue) }.coerceAtLeast(10f)
        val dx = size.width / (history.size - 1).toFloat()

        val ctlPath = Path()
        val atlPath = Path()
        history.forEachIndexed { i, pt ->
            val x = i * dx
            val ctlY = size.height - ((pt.ctlFitness / maxVal).coerceIn(0f, 1f) * (size.height - 10f)) - 5f
            val atlY = size.height - ((pt.atlFatigue / maxVal).coerceIn(0f, 1f) * (size.height - 10f)) - 5f
            if (i == 0) {
                ctlPath.moveTo(x, ctlY)
                atlPath.moveTo(x, atlY)
            } else {
                ctlPath.lineTo(x, ctlY)
                atlPath.lineTo(x, atlY)
            }
        }
        drawPath(atlPath, color = VektorColors.Amber, style = Stroke(width = 2.6f, cap = StrokeCap.Round))
        drawPath(ctlPath, color = VektorColors.Cyan, style = Stroke(width = 3.2f, cap = StrokeCap.Round))
    }
}

/**
 * GitHub-style 13-week (91-day) Activity Consistency Calendar Heatmap.
 */
@Composable
fun ActivityCalendarHeatmap(
    days: List<CalendarHeatmapDay>,
    modifier: Modifier = Modifier
) {
    val palette = listOf(
        Color(0xFF15202B),
        Color(0xFF0A4A3E),
        Color(0xFF0D7C64),
        VektorColors.Emerald,
        VektorColors.Cyan
    )
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(86.dp)
    ) {
        if (days.isEmpty()) return@Canvas
        val cols = 13
        val rows = 7
        val gap = 3.5f
        val cellW = ((size.width - gap * (cols - 1)) / cols).coerceAtLeast(4f)
        val cellH = ((size.height - gap * (rows - 1)) / rows).coerceAtLeast(4f)
        val cellSize = min(cellW, cellH)
        val startX = (size.width - (cols * cellSize + (cols - 1) * gap)) / 2f

        days.take(91).forEachIndexed { idx, day ->
            val col = idx / 7
            val row = idx % 7
            val x = startX + col * (cellSize + gap)
            val y = row * (cellSize + gap)
            drawRoundRect(
                color = palette[day.intensityLevel.coerceIn(0, 4)],
                topLeft = Offset(x, y),
                size = Size(cellSize, cellSize),
                cornerRadius = CornerRadius(3f, 3f)
            )
        }
    }
}

/**
 * 24-hour circadian mobility activity histogram (00:00 .. 23:00).
 */
@Composable
fun HourlyActivityHistogram(
    hourlyCounts: List<Int>,
    modifier: Modifier = Modifier
) {
    val maxC = (hourlyCounts.maxOrNull() ?: 0).coerceAtLeast(1)
    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            if (hourlyCounts.size < 24) return@Canvas
            val slot = size.width / 24f
            val barW = (slot * 0.68f).coerceAtLeast(2f)
            hourlyCounts.take(24).forEachIndexed { h, c ->
                val frac = (c.toFloat() / maxC.toFloat()).coerceIn(0f, 1f)
                val bh = if (c > 0) (size.height * frac).coerceAtLeast(4f) else 2f
                val x = h * slot + (slot - barW) / 2f
                drawRoundRect(
                    color = if (c > 0) VektorColors.Sky else Color(0xFF1C2936),
                    topLeft = Offset(x, size.height - bh),
                    size = Size(barW, bh),
                    cornerRadius = CornerRadius(3f, 3f)
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("00h", "06h", "12h", "18h", "23h").forEach { lbl ->
                Text(lbl, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Skiba D'_bal Anaerobic Reserve Battery Curve (0-100%) with 20% red exhaustion threshold line.
 */
@Composable
fun AnaerobicBatteryChart(
    reserveCurvePct: List<Float>,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(84.dp)
    ) {
        if (reserveCurvePct.size < 2) return@Canvas
        val dx = size.width / (reserveCurvePct.size - 1).toFloat()
        val redLineY = size.height * 0.80f // 20% remaining
        drawLine(
            color = VektorColors.Coral.copy(alpha = 0.45f),
            start = Offset(0f, redLineY),
            end = Offset(size.width, redLineY),
            strokeWidth = 1.5f
        )

        val path = Path()
        val fill = Path()
        reserveCurvePct.forEachIndexed { idx, pct ->
            val x = idx * dx
            val norm = (pct / 100f).coerceIn(0f, 1f)
            val y = size.height - norm * (size.height - 8f) - 4f
            if (idx == 0) {
                path.moveTo(x, y)
                fill.moveTo(x, size.height)
                fill.lineTo(x, y)
            } else {
                path.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(size.width, size.height)
        fill.close()

        val minV = reserveCurvePct.minOrNull() ?: 100f
        val lineCol = when {
            minV <= 20f -> VektorColors.Coral
            minV <= 50f -> VektorColors.Amber
            else -> VektorColors.Emerald
        }
        drawPath(
            path = fill,
            brush = Brush.verticalGradient(listOf(lineCol.copy(alpha = 0.25f), Color.Transparent))
        )
        drawPath(path = path, color = lineCol, style = Stroke(width = 2.8f, cap = StrokeCap.Round))
    }
}

/**
 * 8-Sector Polar Compass Wind-Rose Radar plotting directional travel distance distribution.
 */
@Composable
fun CompassWindRoseChart(
    sectors: List<Float>,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(124.dp)) {
        if (sectors.size < 8) return@Canvas
        val r = min(size.width, size.height) / 2f - 8f
        val c = Offset(size.width / 2f, size.height / 2f)
        val gridCol = VektorColors.Cyan.copy(alpha = 0.22f)
        drawCircle(gridCol, radius = r, center = c, style = Stroke(1.2f))
        drawCircle(gridCol, radius = r * 0.5f, center = c, style = Stroke(1f))
        drawLine(gridCol, Offset(c.x - r, c.y), Offset(c.x + r, c.y), 1f)
        drawLine(gridCol, Offset(c.x, c.y - r), Offset(c.x, c.y + r), 1f)

        val maxShare = (sectors.maxOrNull() ?: 0f).coerceAtLeast(0.05f)
        val poly = Path()
        for (i in 0 until 8) {
            val angleRad = (i * 45.0 - 90.0) * PI / 180.0 // 0=North at top
            val mag = (sectors[i] / maxShare).coerceIn(0.08f, 1f) * r
            val px = c.x + (cos(angleRad) * mag).toFloat()
            val py = c.y + (sin(angleRad) * mag).toFloat()
            if (i == 0) poly.moveTo(px, py) else poly.lineTo(px, py)
        }
        poly.close()
        drawPath(poly, color = VektorColors.Cyan.copy(alpha = 0.26f))
        drawPath(poly, color = VektorColors.Cyan, style = Stroke(width = 2.4f))
    }
}

/**
 * Distance-Aligned Route Comparison Time-Delta Chart:
 * Above zero line (emerald) = current effort is AHEAD (faster) than reference PR;
 * Below zero line (coral) = BEHIND (slower).
 */
@Composable
fun RouteComparisonDeltaChart(
    stations: List<ComparisonStationDelta>,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(82.dp)
    ) {
        if (stations.size < 2) return@Canvas
        val midY = size.height / 2f
        drawLine(
            color = Color(0xFF334155),
            start = Offset(0f, midY),
            end = Offset(size.width, midY),
            strokeWidth = 1.5f
        )
        val maxAbs = stations.maxOf { abs(it.cumulativeTimeDeltaSec) }.coerceAtLeast(5f)
        val dx = size.width / (stations.size - 1).toFloat()
        val halfH = (size.height / 2f) - 6f

        for (i in 1 until stations.size) {
            val prev = stations[i - 1]
            val cur = stations[i]
            // Negate so negative time delta (ahead/faster) plots UPWARD in emerald
            val y1 = midY + (prev.cumulativeTimeDeltaSec / maxAbs).coerceIn(-1f, 1f) * halfH
            val y2 = midY + (cur.cumulativeTimeDeltaSec / maxAbs).coerceIn(-1f, 1f) * halfH
            val segColor = if (cur.cumulativeTimeDeltaSec <= 0f) VektorColors.Emerald else VektorColors.Coral
            drawLine(
                color = segColor,
                start = Offset((i - 1) * dx, y1),
                end = Offset(i * dx, y2),
                strokeWidth = 3f,
                cap = StrokeCap.Round
            )
        }
    }
}
