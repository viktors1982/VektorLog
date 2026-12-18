package com.vektorlog.gps.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vektorlog.gps.domain.DailyDistanceBar
import com.vektorlog.gps.domain.GradeDistribution
import com.vektorlog.gps.ui.theme.VektorColors
import java.time.format.TextStyle
import java.util.Locale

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
