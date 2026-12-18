package com.vektorlog.gps.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vektorlog.gps.VektorLogApp
import com.vektorlog.gps.widget.VektorLogGlanceWidget
import java.util.concurrent.TimeUnit

class TrackingWatchdogWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VektorLogApp ?: return Result.success()
        val container = app.container
        runCatching {
            container.trackingRepository.runRetentionCleanup()
            container.mapTileCacheManager.pruneIfOversized()

            val active = container.database.trackDao().getActiveTrack()
            if (active != null && !container.trackingRepository.isServiceRunning.value) {
                container.settingsRepository.setTrackingInterrupted(true, active.id)
            }
            VektorLogGlanceWidget.updateAll(applicationContext)
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "vektorlog_maintenance_watchdog"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<TrackingWatchdogWorker>(6, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
