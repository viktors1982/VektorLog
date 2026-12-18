package com.vektorlog.gps.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.vektorlog.gps.VektorLogApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Flags interrupted active tracking sessions across device reboots / app upgrades so MainActivity
 * can seamlessly auto-resume (respecting Android 14-16 background FGS start policies).
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? VektorLogApp ?: return@launch
                val active = app.container.database.trackDao().getActiveTrack()
                if (active != null) {
                    app.container.settingsRepository.setTrackingInterrupted(true, active.id)
                }
                TrackingWatchdogWorker.schedule(context)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
