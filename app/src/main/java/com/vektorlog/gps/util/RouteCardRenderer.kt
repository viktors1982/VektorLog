package com.vektorlog.gps.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.domain.GeoMath
import com.vektorlog.gps.domain.GeoPoint
import com.vektorlog.gps.domain.PrivacyZoneRedactor
import java.io.File
import java.io.FileOutputStream

/**
 * Generates a crisp 1080x1350 OLED Pure Black route story card PNG with privacy-zone redaction,
 * stylized glowing vector route silhouette, key telemetry stats, and VektorLog branding.
 */
object RouteCardRenderer {

    fun renderToFile(
        context: Context,
        track: TrackEntity,
        points: List<TrackPointEntity>,
        privacyZones: List<SavedPlaceEntity>,
        redactPrivacy: Boolean,
        unitSystem: UnitSystem
    ): File {
        val redacted = PrivacyZoneRedactor.redact(points, emptyList(), privacyZones, redactPrivacy).points
        val drawPoints = if (redacted.size >= 2) redacted else points

        val width = 1080
        val height = 1350
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Pure OLED black backdrop
        canvas.drawColor(Color.BLACK)

        // Subtle tactical border frame
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#162A38")
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawRoundRect(RectF(36f, 36f, width - 36f, height - 36f), 42f, 42f, borderPaint)

        // Header
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00E5FF")
            textSize = 44f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.08f
        }
        canvas.drawText("VEKTORLOG", 84f, 126f, titlePaint)

        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#10B981")
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText(track.transportMode.name, width - 84f, 122f, badgePaint)

        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 54f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText(track.name.take(28), 84f, 206f, namePaint)

        val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8FA3B3")
            textSize = 30f
        }
        canvas.drawText(FormatUtils.formatDateTime(track.startedAtMs), 84f, 254f, datePaint)

        // Route viewport box
        val mapRect = RectF(84f, 300f, width - 84f, 920f)
        val mapBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#060D14")
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(mapRect, 32f, 32f, mapBgPaint)

        // Tactical grid lines inside route box
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0E1F2E")
            strokeWidth = 1.5f
        }
        for (i in 1..7) {
            val gx = mapRect.left + mapRect.width() * (i / 8f)
            canvas.drawLine(gx, mapRect.top, gx, mapRect.bottom, gridPaint)
        }
        for (i in 1..5) {
            val gy = mapRect.top + mapRect.height() * (i / 6f)
            canvas.drawLine(mapRect.left, gy, mapRect.right, gy, gridPaint)
        }

        // Draw route polyline fitted into mapRect
        if (drawPoints.size >= 2) {
            val norms = drawPoints.map { GeoMath.latLonToNormalized(it.latitude, it.longitude) }
            val minX = norms.minOf { it.x }
            val maxX = norms.maxOf { it.x }
            val minY = norms.minOf { it.y }
            val maxY = norms.maxOf { it.y }
            val spanX = (maxX - minX).coerceAtLeast(1e-7)
            val spanY = (maxY - minY).coerceAtLeast(1e-7)

            val pad = 64f
            val availW = mapRect.width() - pad * 2
            val availH = mapRect.height() - pad * 2
            val scale = minOf(availW / spanX, availH / spanY)
            val offsetX = mapRect.left + pad + (availW - (spanX * scale).toFloat()) / 2f
            val offsetY = mapRect.top + pad + (availH - (spanY * scale).toFloat()) / 2f

            val path = Path()
            norms.forEachIndexed { idx, n ->
                val px = offsetX + ((n.x - minX) * scale).toFloat()
                val py = offsetY + ((n.y - minY) * scale).toFloat()
                if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }

            // Outer glow
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#4400E5FF")
                style = Paint.Style.STROKE
                strokeWidth = 22f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            canvas.drawPath(path, glowPaint)

            // Main gradient stroke
            val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 9f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                shader = LinearGradient(
                    mapRect.left, mapRect.top, mapRect.right, mapRect.bottom,
                    intArrayOf(
                        Color.parseColor("#00E5FF"),
                        Color.parseColor("#10B981"),
                        Color.parseColor("#F59E0B")
                    ),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawPath(path, routePaint)

            // Start & End dots
            val firstN = norms.first()
            val lastN = norms.last()
            val sx = offsetX + ((firstN.x - minX) * scale).toFloat()
            val sy = offsetY + ((firstN.y - minY) * scale).toFloat()
            val ex = offsetX + ((lastN.x - minX) * scale).toFloat()
            val ey = offsetY + ((lastN.y - minY) * scale).toFloat()
            val startDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#10B981") }
            val endDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF5252") }
            canvas.drawCircle(sx, sy, 14f, startDot)
            canvas.drawCircle(ex, ey, 14f, endDot)
        }

        // Stats grid (2 rows x 3 columns)
        val stats = listOf(
            "DISTANCE" to FormatUtils.formatDistance(track.distanceMeters, unitSystem),
            "DURATION" to FormatUtils.formatDuration(track.totalDurationMs),
            "ELEV GAIN" to "+${FormatUtils.formatAltitude(track.elevationGainM, unitSystem)}",
            "AVG SPEED" to FormatUtils.formatSpeed(track.avgSpeedMps, unitSystem),
            "MAX SPEED" to FormatUtils.formatSpeed(track.maxSpeedMps, unitSystem),
            "POINTS" to "${track.pointCount}"
        )

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#78909C")
            textSize = 26f
            letterSpacing = 0.06f
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 44f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val colW = (width - 168f) / 3f
        stats.forEachIndexed { idx, (label, value) ->
            val col = idx % 3
            val row = idx / 3
            val x = 84f + col * colW
            val y = 1005f + row * 135f
            canvas.drawText(label, x, y, labelPaint)
            canvas.drawText(value, x, y + 54f, valuePaint)
        }

        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#546E7A")
            textSize = 24f
        }
        val privacyNote = if (redactPrivacy && privacyZones.any { it.isPrivacyZone }) {
            " • Privacy Zones Protected"
        } else {
            ""
        }
        canvas.drawText("100% Local-First GPS Telemetry$privacyNote", 84f, height - 76f, footerPaint)

        val dir = File(context.cacheDir, "cards").apply { mkdirs() }
        val file = File(dir, "vektorlog_route_${track.id}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        bitmap.recycle()
        return file
    }
}
