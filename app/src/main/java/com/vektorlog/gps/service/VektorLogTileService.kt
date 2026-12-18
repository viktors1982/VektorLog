package com.vektorlog.gps.service

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogApp
import com.vektorlog.gps.data.model.TrackingState
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.util.FormatUtils

class VektorLogTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val app = application as? VektorLogApp ?: return
        val repo = app.container.trackingRepository
        when (repo.trackingState.value) {
            TrackingState.IDLE -> LocationTrackerService.start(this)
            TrackingState.RECORDING, TrackingState.AUTO_PAUSED -> LocationTrackerService.pause(this)
            TrackingState.PAUSED -> LocationTrackerService.resume(this)
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val app = application as? VektorLogApp ?: return
        val repo = app.container.trackingRepository
        val state = repo.trackingState.value
        val telemetry = repo.liveTelemetry.value

        tile.label = getString(R.string.app_name)
        when (state) {
            TrackingState.RECORDING, TrackingState.AUTO_PAUSED -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = FormatUtils.formatDistance(telemetry.distanceMeters, UnitSystem.METRIC)
                }
            }
            TrackingState.PAUSED -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = getString(R.string.status_paused)
                }
            }
            TrackingState.IDLE -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = getString(R.string.status_ready)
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
