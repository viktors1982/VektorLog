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
import com.vektorlog.gps.R
import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.domain.GeoMath
import com.vektorlog.gps.domain.GeoPrivacyObfuscator
import com.vektorlog.gps.domain.PrivacyExportOptions
import com.vektorlog.gps.ui.labelRes
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Generates a crisp 1080x1350 OLED Pure Black route story card PNG with privacy-zone redaction,
 * stylized glowing vector route silhouette, key telemetry stats, and VektorLog branding.
 */
object RouteCardRenderer {

    internal enum class CardPrivacyBadge {
        NONE,
        PRIVACY_ZONES_ONLY,
        PRIVACY_SHIELD_ACTIVE
    }

    /**
     * Returns contiguous visible point segments after applying full [PrivacyExportOptions]
     * (Privacy Zone redaction, Endpoint Crop Shield, Planar Laplace Differential Privacy,
     * and Timestamp Routine Scrubbing).
     * Crucially: when privacy zones or endpoint crop hide the route, redacted points are NEVER
     * leaked (even if all points are removed) and privacy-zone gaps always split the polyline
     * instead of drawing a bridge straight across a private area.
     */
    internal fun selectVisibleSegments(
        points: List<TrackPointEntity>,
        privacyZones: List<SavedPlaceEntity>,
        redactPrivacy: Boolean,
        privacyOptions: PrivacyExportOptions? = null,
        randomDouble: (() -> Double)? = null
    ): List<List<TrackPointEntity>> {
        if (points.isEmpty()) return emptyList()
        val effOpts = privacyOptions ?: PrivacyExportOptions(redactPrivacyZones = redactPrivacy)
        return if (randomDouble != null) {
            GeoPrivacyObfuscator.obfuscateSegmented(points, privacyZones, effOpts, randomDouble)
        } else {
            GeoPrivacyObfuscator.obfuscateSegmented(points, privacyZones, effOpts)
        }
    }

    /**
     * Formats the date/time subtitle line under the track name on the OLED story card.
     * When [PrivacyExportOptions.stripTimestamps] is true, the real recording timestamp
     * ([startedAtMs]) is NEVER returned — returns [scrubbedLabel] (or empty string if omitted).
     */
    internal fun resolveDateSubtitle(
        startedAtMs: Long,
        privacyOptions: PrivacyExportOptions,
        scrubbedLabel: String? = null
    ): String {
        if (privacyOptions.stripTimestamps) {
            return scrubbedLabel?.trim().orEmpty()
        }
        return FormatUtils.formatDateTime(startedAtMs)
    }

    internal fun resolvePrivacyBadge(
        privacyZones: List<SavedPlaceEntity>,
        privacyOptions: PrivacyExportOptions
    ): CardPrivacyBadge {
        val hasV3Obfuscation = privacyOptions.endpointTrimMeters > 0.0 ||
            privacyOptions.geoIndistinguishabilityRadiusMeters > 0.0 ||
            privacyOptions.stripTimestamps
        if (hasV3Obfuscation) return CardPrivacyBadge.PRIVACY_SHIELD_ACTIVE
        if (privacyOptions.redactPrivacyZones && privacyZones.any { it.isPrivacyZone }) {
            return CardPrivacyBadge.PRIVACY_ZONES_ONLY
        }
        return CardPrivacyBadge.NONE
    }

    internal fun isRouteHiddenByPrivacy(
        originalPoints: List<TrackPointEntity>,
        visibleSegments: List<List<TrackPointEntity>>,
        privacyZones: List<SavedPlaceEntity>,
        privacyOptions: PrivacyExportOptions
    ): Boolean {
        if (originalPoints.isEmpty()) return false
        val visiblePointCount = visibleSegments.sumOf { it.size }
        if (visiblePointCount >= 2 || visiblePointCount >= originalPoints.size) return false
        val hasZoneRedaction = privacyOptions.redactPrivacyZones && privacyZones.any { it.isPrivacyZone }
        val hasEndpointCrop = privacyOptions.endpointTrimMeters > 0.0
        return hasZoneRedaction || hasEndpointCrop
    }

    fun renderToFile(
        context: Context,
        track: TrackEntity,
        points: List<TrackPointEntity>,
        privacyZones: List<SavedPlaceEntity>,
        redactPrivacy: Boolean,
        unitSystem: UnitSystem,
        privacyOptions: PrivacyExportOptions? = null
    ): File {
        val effOpts = privacyOptions ?: PrivacyExportOptions(redactPrivacyZones = redactPrivacy)
        val visibleSegments = selectVisibleSegments(points, privacyZones, effOpts.redactPrivacyZones, effOpts)
        val drawPoints = visibleSegments.flatten()
        val l10n = AppLocaleManager.wrapContext(context)
        val l10nLocale = l10n.resources.configuration.locales.let { if (!it.isEmpty) it[0] else Locale.getDefault() }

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
        canvas.drawText(
            l10n.getString(track.transportMode.labelRes()).uppercase(l10nLocale),
            width - 84f,
            122f,
            badgePaint
        )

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
        val dateSubtitle = resolveDateSubtitle(
            startedAtMs = track.startedAtMs,
            privacyOptions = effOpts,
            scrubbedLabel = l10n.getString(R.string.card_timestamp_anonymized)
        )
        if (dateSubtitle.isNotEmpty()) {
            canvas.drawText(dateSubtitle, 84f, 254f, datePaint)
        }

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

        // Draw route polyline segments fitted into mapRect (never drawing across redacted privacy zones)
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
            for (seg in visibleSegments) {
                if (seg.size < 2) continue
                seg.forEachIndexed { idx, pt ->
                    val n = GeoMath.latLonToNormalized(pt.latitude, pt.longitude)
                    val px = offsetX + ((n.x - minX) * scale).toFloat()
                    val py = offsetY + ((n.y - minY) * scale).toFloat()
                    if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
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

            // Start & End dots (of visible redacted route only)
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
        } else if (isRouteHiddenByPrivacy(points, visibleSegments, privacyZones, effOpts)) {
            val shieldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#8FA3B3")
                textSize = 32f
                textAlign = Paint.Align.CENTER
            }
            val noticeRes = if (effOpts.endpointTrimMeters > 0.0) {
                R.string.card_privacy_hidden_notice
            } else {
                R.string.card_redacted_notice
            }
            canvas.drawText(
                l10n.getString(noticeRes),
                mapRect.centerX(),
                mapRect.centerY(),
                shieldPaint
            )
        }

        // Stats grid (2 rows x 3 columns)
        val stats = listOf(
            l10n.getString(R.string.card_stat_distance) to FormatUtils.formatDistance(track.distanceMeters, unitSystem),
            l10n.getString(R.string.card_stat_duration) to FormatUtils.formatDuration(track.totalDurationMs),
            l10n.getString(R.string.card_stat_elev_gain) to "+${FormatUtils.formatAltitude(track.elevationGainM, unitSystem)}",
            l10n.getString(R.string.card_stat_avg_speed) to FormatUtils.formatSpeed(track.avgSpeedMps, unitSystem),
            l10n.getString(R.string.card_stat_max_speed) to FormatUtils.formatSpeed(track.maxSpeedMps, unitSystem),
            l10n.getString(R.string.card_stat_points) to "${track.pointCount}"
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
        val privacyNote = when (resolvePrivacyBadge(privacyZones, effOpts)) {
            CardPrivacyBadge.PRIVACY_SHIELD_ACTIVE -> " • ${l10n.getString(R.string.card_footer_privacy_shield)}"
            CardPrivacyBadge.PRIVACY_ZONES_ONLY -> " • ${l10n.getString(R.string.card_footer_privacy_protected)}"
            CardPrivacyBadge.NONE -> ""
        }
        canvas.drawText("${l10n.getString(R.string.card_footer_telemetry)}$privacyNote", 84f, height - 76f, footerPaint)

        val dir = File(context.cacheDir, "cards").apply { mkdirs() }
        val file = File(dir, "vektorlog_route_${track.id}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        bitmap.recycle()
        return file
    }
}
