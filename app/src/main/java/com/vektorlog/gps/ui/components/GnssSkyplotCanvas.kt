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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vektorlog.gps.R
import com.vektorlog.gps.data.model.GnssConstellation
import com.vektorlog.gps.data.model.GnssSnapshot
import com.vektorlog.gps.ui.theme.VektorColors
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Polar GNSS Satellite Skyplot Radar + C/N0 signal strength bar chart.
 * Displays live GPS, Galileo, GLONASS, BeiDou, QZSS satellites by azimuth/elevation,
 * highlighting used-in-fix satellites and Dual-Frequency L5/E5a carrier locks.
 */
@Composable
fun GnssSkyplotView(
    snapshot: GnssSnapshot,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Canvas(modifier = Modifier.size(156.dp)) {
                val radius = min(size.width, size.height) / 2f - 10f
                val center = Offset(size.width / 2f, size.height / 2f)

                val ringColor = VektorColors.Cyan.copy(alpha = 0.22f)
                // Elevation rings: 0° (horizon), 30°, 60°
                drawCircle(ringColor, radius = radius, center = center, style = Stroke(1.5f))
                drawCircle(ringColor, radius = radius * 0.66f, center = center, style = Stroke(1f))
                drawCircle(ringColor, radius = radius * 0.33f, center = center, style = Stroke(1f))

                // Crosshairs N-S and E-W
                drawLine(ringColor, Offset(center.x, center.y - radius), Offset(center.x, center.y + radius), 1f)
                drawLine(ringColor, Offset(center.x - radius, center.y), Offset(center.x + radius, center.y), 1f)

                // Plot satellites
                for (sat in snapshot.satellites) {
                    val elevFrac = ((90f - sat.elevationDeg.coerceIn(0f, 90f)) / 90f)
                    val azRad = Math.toRadians(sat.azimuthDeg.toDouble() - 90.0)
                    val sx = center.x + (radius * elevFrac * cos(azRad)).toFloat()
                    val sy = center.y + (radius * elevFrac * sin(azRad)).toFloat()
                    val color = VektorColors.forConstellation(sat.constellation)

                    if (sat.isDualFrequencyL5) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.85f),
                            radius = 7.5f,
                            center = Offset(sx, sy),
                            style = Stroke(1.6f)
                        )
                    }
                    drawCircle(
                        color = if (sat.usedInFix) color else color.copy(alpha = 0.35f),
                        radius = if (sat.usedInFix) 4.8f else 3.2f,
                        center = Offset(sx, sy)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.gnss_grade_sats,
                        snapshot.totalVisible,
                        snapshot.qualityGrade,
                        snapshot.usedInFix,
                        snapshot.totalVisible
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = VektorColors.Cyan
                )
                Text(
                    text = stringResource(R.string.gnss_avg_cn0, snapshot.avgCn0DbHz),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.gnss_dual_band_l5,
                        snapshot.l5DualBandCount,
                        snapshot.l5DualBandCount
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (snapshot.l5DualBandCount > 0) VektorColors.Emerald else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (snapshot.hdop != null && snapshot.vdop != null && snapshot.pdop != null) {
                    Text(
                        text = stringResource(R.string.gnss_dop_fmt, snapshot.hdop, snapshot.vdop, snapshot.pdop),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (snapshot.hdop <= 1.8f) VektorColors.Emerald else VektorColors.Amber
                    )
                }
                if (snapshot.ttffMs != null) {
                    Text(
                        text = stringResource(R.string.gnss_ttff, snapshot.ttffMs / 1000f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(2.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ConstellationDot("GPS", GnssConstellation.GPS)
                    ConstellationDot("GAL", GnssConstellation.GALILEO)
                    ConstellationDot("GLO", GnssConstellation.GLONASS)
                    ConstellationDot("BDS", GnssConstellation.BEIDOU)
                }
            }
        }

        // Top-14 satellite C/N0 bar meter
        val topSats = snapshot.satellites.sortedByDescending { it.cn0DbHz }.take(14)
        if (topSats.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
            ) {
                val barSlot = size.width / topSats.size.coerceAtLeast(1)
                val barW = (barSlot * 0.65f).coerceAtLeast(4f)
                topSats.forEachIndexed { idx, sat ->
                    val frac = (sat.cn0DbHz / 50f).coerceIn(0.05f, 1f)
                    val bh = size.height * frac
                    val x = idx * barSlot + (barSlot - barW) / 2f
                    val color = VektorColors.forConstellation(sat.constellation)
                    drawRoundRect(
                        color = if (sat.usedInFix) color else color.copy(alpha = 0.3f),
                        topLeft = Offset(x, size.height - bh),
                        size = Size(barW, bh),
                        cornerRadius = CornerRadius(4f, 4f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ConstellationDot(label: String, constellation: GnssConstellation) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.size(7.dp)) {
            drawCircle(VektorColors.forConstellation(constellation))
        }
        Spacer(Modifier.width(3.dp))
        Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
