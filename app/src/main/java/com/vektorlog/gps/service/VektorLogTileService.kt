package com.vektorlog.gps.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.vektorlog.gps.MainActivity
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogApp
import com.vektorlog.gps.data.model.TrackingState
import com.vektorlog.gps.util.AppLocaleManager
import com.vektorlog.gps.util.AppShortcutsManager
import com.vektorlog.gps.util.FormatUtils
import com.vektorlog.gps.util.ShortcutAction

class VektorLogTileService : TileService() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val app = application as? VektorLogApp ?: return
        val repo = app.container.trackingRepository
        when (repo.trackingState.value) {
            TrackingState.IDLE -> {
                if (!LocationTrackerService.hasLocationPermission(this) ||
                    !LocationTrackerService.start(this)
                ) {
                    openMainActivityForTracking()
                }
            }
            TrackingState.RECORDING, TrackingState.AUTO_PAUSED -> LocationTrackerService.pause(this)
            TrackingState.PAUSED -> LocationTrackerService.resume(this)
        }
        refreshTile()
    }

    private fun openMainActivityForTracking() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(AppShortcutsManager.EXTRA_SHORTCUT_TARGET, ShortcutAction.START_TRACKING.id)
        }
        runCatching {
            val wrapper = PendingIntentActivityWrapper(this, 4102, intent, 0, false)
            TileServiceCompat.startActivityAndCollapse(this, wrapper)
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val app = application as? VektorLogApp ?: return
        val repo = app.container.trackingRepository
        val units = app.container.settingsRepository.getCachedUnitSystem()
        val state = repo.trackingState.value
        val telemetry = repo.liveTelemetry.value

        val l10n = AppLocaleManager.wrapContext(this)
        tile.label = l10n.getString(R.string.app_name)
        when (state) {
            TrackingState.RECORDING, TrackingState.AUTO_PAUSED -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = FormatUtils.formatDistance(telemetry.distanceMeters, units)
                }
            }
            TrackingState.PAUSED -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = l10n.getString(R.string.status_paused)
                }
            }
            TrackingState.IDLE -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = l10n.getString(R.string.status_ready)
                }
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileSync(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, VektorLogTileService::class.java))
            }
        }
    }
}
