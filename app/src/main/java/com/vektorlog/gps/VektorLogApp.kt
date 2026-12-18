package com.vektorlog.gps

import android.app.Application
import com.vektorlog.gps.data.local.VektorLogDatabase
import com.vektorlog.gps.data.prefs.SettingsRepository
import com.vektorlog.gps.data.repository.TrackingRepository
import com.vektorlog.gps.service.MapTileCacheManager
import com.vektorlog.gps.service.TrackingWatchdogWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

class VektorLogContainer(app: Application) {
    /** Unique token per OS process launch; allows Activity recreation to detect OS process death cleanly. */
    val processSessionToken: String = UUID.randomUUID().toString()
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val database: VektorLogDatabase = VektorLogDatabase.getInstance(app)
    val settingsRepository: SettingsRepository = SettingsRepository(app)
    val mapTileCacheManager: MapTileCacheManager = MapTileCacheManager(app)
    val trackingRepository: TrackingRepository = TrackingRepository(
        context = app,
        database = database,
        trackDao = database.trackDao(),
        waypointDao = database.waypointDao(),
        savedPlaceDao = database.savedPlaceDao(),
        settingsRepository = settingsRepository
    )
}

class VektorLogApp : Application() {

    lateinit var container: VektorLogContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = VektorLogContainer(this)
        TrackingWatchdogWorker.schedule(this)
        container.applicationScope.launch(Dispatchers.IO) {
            val ghostId = container.settingsRepository.getCurrentSettings().activeGhostTrackId
            if (ghostId > 0L) {
                container.trackingRepository.loadGhostTrack(ghostId)
            }
        }
    }
}
