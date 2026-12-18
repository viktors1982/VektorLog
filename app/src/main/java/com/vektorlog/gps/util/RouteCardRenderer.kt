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
     * Formats the headline track title on the OLED story card.
     * When [PrivacyExportOptions.stripTimestamps] is true, auto-generated date/time track names
     * (e.g. `"Track Oct 27 • 08:15"`, `"Maršruts okt. 27 • 08:15"`, `"Timeline 2026-05-01"`)
     * and embedded dates/clock times are scrubbed so recording routine timestamps never leak.
     */
    internal fun resolveCardTitle(
        trackName: String,
        privacyOptions: PrivacyExportOptions,
        fallbackTitle: String = ""
    ): String {
        val effectiveFallback = fallbackTitle.trim().ifBlank { "Private Route" }
        return GeoPrivacyObfuscator.sanitizeTrackTitle(
            rawName = trackName,
            stripTimestamps = privacyOptions.stripTimestamps,
            fallbackTitle = effectiveFallback
        ).take(28)
    }

    /**
     * Retains only finite-coordinate polyline segments with at least 2 points so orphaned
     * 1-point remnants after Privacy Zone splits or Endpoint Cropping never warp the viewport
     * or draw floating disconnected dots without a route line.
     */
    internal fun drawableSegments(
        visibleSegments: List<List<TrackPointEntity>>
    ): List<List<TrackPointEntity>> {
        return visibleSegments.mapNotNull { seg ->
            val finite = seg.filter { it.latitude.isFinite() && it.longitude.isFinite() }
            if (finite.size >= 2) finite else null
        }
    }

    /**
     * Projects drawable route segments into card canvas coordinates inside `[left, right] x [top, bottom]`
     * with inner padding [pad], continuously unwrapping longitude across the ±180° antimeridian so
     * dateline crossings and Planar Laplace DP perturbations near ±180° render cleanly at full scale.
     */
    internal fun projectSegmentsToCanvas(
        visibleSegments: List<List<TrackPointEntity>>,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        pad: Float = 64f
    ): List<List<Pair<Float, Float>>> {
        val drawable = drawableSegments(visibleSegments)
        if (drawable.isEmpty()) return emptyList()

        var hasPrev = false
        var prevRawX = 0.0
        var prevUnwrappedX = 0.0
        val unwrappedSegments = drawable.map { seg ->
            seg.map { pt ->
                val n = GeoMath.latLonToNormalized(pt.latitude, pt.longitude)
                val unwrappedX = if (!hasPrev) {
                    hasPrev = true
                    n.x
                } else {
                    var dx = n.x - prevRawX
                    if (dx > 0.5) dx -= 1.0
                    if (dx < -0.5) dx += 1.0
                    prevUnwrappedX + dx
                }
                prevRawX = n.x
                prevUnwrappedX = unwrappedX
                unwrappedX to n.y
            }
        }

        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (seg in unwrappedSegments) {
            for ((ux, uy) in seg) {
                if (ux < minX) minX = ux
                if (ux > maxX) maxX = ux
                if (uy < minY) minY = uy
                if (uy > maxY) maxY = uy
            }
        }

        val availW = ((right - left) - pad * 2f).toDouble().coerceAtLeast(1.0)
        val availH = ((bottom - top) - pad * 2f).toDouble().coerceAtLeast(1.0)
        val rawSpanX = maxX - minX
        val rawSpanY = maxY - minY

        if (rawSpanX < 1e-9 && rawSpanY < 1e-9) {
            val cx = (left + right) / 2f
            val cy = (top + bottom) / 2f
            return unwrappedSegments.map { seg -> seg.map { cx to cy } }
        }

        val scaleX = if (rawSpanX > 1e-9) availW / rawSpanX else Double.POSITIVE_INFINITY
        val scaleY = if (rawSpanY > 1e-9) availH / rawSpanY else Double.POSITIVE_INFINITY
        val scale = minOf(scaleX, scaleY)
        val offsetX = left + pad + ((availW - rawSpanX * scale) / 2.0).toFloat()
        val offsetY = top + pad + ((availH - rawSpanY * scale) / 2.0).toFloat()

        return unwrappedSegments.map { seg ->
            seg.map { (ux, uy) ->
                val px = offsetX + ((ux - minX) * scale).toFloat()
                val py = offsetY + ((uy - minY) * scale).toFloat()
                px to py
            }
        }
    }

    internal fun resolveDisplayedPointCount(
        originalPoints: List<TrackPointEntity>,
        visibleSegments: List<List<TrackPointEntity>>,
        trackPointCount: Int
    ): Int {
        if (originalPoints.isEmpty()) return trackPointCount.coerceAtLeast(0)
        val drawableCount = drawableSegments(visibleSegments).sumOf { it.size }
        if (drawableCount > 0) return drawableCount
        val visibleCount = visibleSegments.sumOf { it.size }
        return if (visibleCount == originalPoints.size) visibleCount else 0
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
        if (drawableSegments(visibleSegments).isNotEmpty()) return false
        val visiblePointCount = visibleSegments.sumOf { it.size }
        if (visiblePointCount >= originalPoints.size) return false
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
        val l10n = AppLocaleManager.wrapContext(context)
        val l10nLocale = l10n.resources.configuration.locales.let { if (!it.isEmpty) it[0] else Locale.getDefault() }

        val width = 1080
        val height = 1350
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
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
            val cardTitle = resolveCardTitle(
                trackName = track.name,
                privacyOptions = effOpts,
                fallbackTitle = l10n.getString(R.string.card_anonymized_title)
            )
            canvas.drawText(cardTitle, 84f, 206f, namePaint)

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

            // Draw route polyline segments fitted into mapRect (never bridging redacted privacy zones)
            val projectedSegments = projectSegmentsToCanvas(
                visibleSegments = visibleSegments,
                left = mapRect.left,
                top = mapRect.top,
                right = mapRect.right,
                bottom = mapRect.bottom,
                pad = 64f
            )
            if (projectedSegments.isNotEmpty()) {
                val path = Path()
                for (seg in projectedSegments) {
                    seg.forEachIndexed { idx, (px, py) ->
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

                // Start & End dots (strictly on rendered drawable polyline endpoints)
                val (sx, sy) = projectedSegments.first().first()
                val (ex, ey) = projectedSegments.last().last()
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
            val displayedPoints = resolveDisplayedPointCount(points, visibleSegments, track.pointCount)
            val stats = listOf(
                l10n.getString(R.string.card_stat_distance) to FormatUtils.formatDistance(track.distanceMeters, unitSystem),
                l10n.getString(R.string.card_stat_duration) to FormatUtils.formatDuration(track.totalDurationMs),
                l10n.getString(R.string.card_stat_elev_gain) to "+${FormatUtils.formatAltitude(track.elevationGainM, unitSystem)}",
                l10n.getString(R.string.card_stat_avg_speed) to FormatUtils.formatSpeed(track.avgSpeedMps, unitSystem),
                l10n.getString(R.string.card_stat_max_speed) to FormatUtils.formatSpeed(track.maxSpeedMps, unitSystem),
                l10n.getString(R.string.card_stat_points) to "$displayedPoints"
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
            val tmpFile = File.createTempFile("vektorlog_route_${track.id}_", ".tmp", dir)
            try {
                FileOutputStream(tmpFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
                if (!tmpFile.renameTo(file)) {
                    tmpFile.copyTo(file, overwrite = true)
                    tmpFile.delete()
                }
            } catch (e: Throwable) {
                tmpFile.delete()
                throw e
            }
            return file
        } finally {
            bitmap.recycle()
        }
    }
}
