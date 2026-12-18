package com.vektorlog.gps.widget

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.vektorlog.gps.MainActivity
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogApp
import com.vektorlog.gps.data.model.TrackingState
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.service.LocationTrackerService
import com.vektorlog.gps.util.AppLocaleManager
import com.vektorlog.gps.util.FormatUtils
import java.util.Locale

class ToggleTrackingWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext as? VektorLogApp ?: return
        when (app.container.trackingRepository.trackingState.value) {
            TrackingState.IDLE -> LocationTrackerService.start(context)
            TrackingState.RECORDING, TrackingState.AUTO_PAUSED -> LocationTrackerService.pause(context)
            TrackingState.PAUSED -> LocationTrackerService.resume(context)
        }
        VektorLogGlanceWidget.updateAll(context)
    }
}

class DropPinWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        LocationTrackerService.dropWaypoint(context)
    }
}

class VektorLogGlanceWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as? VektorLogApp
        val repo = app?.container?.trackingRepository
        val settings = runCatching { app?.container?.settingsRepository?.getCurrentSettings() }.getOrNull()
        val unitSystem = settings?.unitSystem ?: UnitSystem.METRIC
        val state = repo?.trackingState?.value ?: TrackingState.IDLE
        val telemetry = repo?.liveTelemetry?.value
        val sats = repo?.gnssSnapshot?.value?.usedInFix ?: 0

        val l10n = AppLocaleManager.wrapContext(context)
        val l10nLocale = l10n.resources.configuration.locales.let { if (!it.isEmpty) it[0] else Locale.getDefault() }
        val stateText = when (state) {
            TrackingState.RECORDING -> l10n.getString(R.string.status_recording)
            TrackingState.PAUSED -> l10n.getString(R.string.status_paused)
            TrackingState.AUTO_PAUSED -> l10n.getString(R.string.status_auto_paused)
            TrackingState.IDLE -> l10n.getString(R.string.status_ready)
        }
        val toggleLabel = when (state) {
            TrackingState.RECORDING, TrackingState.AUTO_PAUSED -> l10n.getString(R.string.action_pause).uppercase(l10nLocale)
            TrackingState.PAUSED -> l10n.getString(R.string.action_resume).uppercase(l10nLocale)
            TrackingState.IDLE -> l10n.getString(R.string.action_start).uppercase(l10nLocale)
        }
        val pinLabel = l10n.getString(R.string.action_pin).uppercase(l10nLocale)
        val satLabel = l10n.resources.getQuantityString(R.plurals.sat_short_fmt, sats, sats)

        provideContent {
            val bg = ColorProvider(Color(0xFF060B10))
            val accent = ColorProvider(Color(0xFF00E5FF))
            val green = ColorProvider(Color(0xFF10B981))
            val muted = ColorProvider(Color(0xFF8FA3B3))
            val white = ColorProvider(Color.White)

            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(bg)
                    .padding(12.dp)
                    .clickable(actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "VEKTORLOG",
                        style = TextStyle(color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    )
                    Spacer(modifier = GlanceModifier.defaultWeight())
                    Text(
                        text = stateText,
                        style = TextStyle(
                            color = if (state == TrackingState.RECORDING) green else muted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    )
                }

                Spacer(modifier = GlanceModifier.height(6.dp))

                Row(modifier = GlanceModifier.fillMaxWidth()) {
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        Text(
                            text = FormatUtils.formatDistance(telemetry?.distanceMeters ?: 0.0, unitSystem),
                            style = TextStyle(color = white, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "${FormatUtils.formatSpeed(telemetry?.speedMps ?: 0f, unitSystem)} • $satLabel",
                            style = TextStyle(color = muted, fontSize = 11.sp)
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = toggleLabel,
                            modifier = GlanceModifier
                                .background(ColorProvider(Color(0xFF122636)))
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .clickable(actionRunCallback<ToggleTrackingWidgetAction>()),
                            style = TextStyle(color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        )
                        Spacer(modifier = GlanceModifier.width(6.dp))
                        Text(
                            text = pinLabel,
                            modifier = GlanceModifier
                                .background(ColorProvider(Color(0xFF122636)))
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .clickable(actionRunCallback<DropPinWidgetAction>()),
                            style = TextStyle(color = green, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }
    }

    companion object {
        suspend fun updateAll(context: Context) {
            runCatching { VektorLogGlanceWidget().updateAll(context) }
        }
    }
}

class VektorLogWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = VektorLogGlanceWidget()
}
