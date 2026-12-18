package com.vektorlog.gps.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.vektorlog.gps.MainActivity
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogApp
import com.vektorlog.gps.data.local.TrackEntity
import com.vektorlog.gps.data.local.TrackPointEntity
import com.vektorlog.gps.data.model.BarometerSnapshot
import com.vektorlog.gps.data.model.GnssConstellation
import com.vektorlog.gps.data.model.GnssSnapshot
import com.vektorlog.gps.data.model.LiveLocationTelemetry
import com.vektorlog.gps.data.model.SatelliteInfo
import com.vektorlog.gps.data.model.TrackingProfile
import com.vektorlog.gps.data.model.TrackingState
import com.vektorlog.gps.data.model.WaypointCategory
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.domain.ActivityModeClassifier
import com.vektorlog.gps.domain.BarometerAltitudeEngine
import com.vektorlog.gps.domain.BiomechanicsAnalyticsEngine
import com.vektorlog.gps.domain.FilterConfig
import com.vektorlog.gps.domain.FilterDecision
import com.vektorlog.gps.domain.GeofenceEngine
import com.vektorlog.gps.domain.GhostRouteEngine
import com.vektorlog.gps.domain.GnssGeometryEngine
import com.vektorlog.gps.domain.RawGpsFix
import com.vektorlog.gps.domain.RejectionReason
import com.vektorlog.gps.domain.TrackAnalyticsEngine
import com.vektorlog.gps.domain.TrackPointFilter
import com.vektorlog.gps.domain.TrackingGuardEngine
import com.vektorlog.gps.util.AppLocaleManager
import com.vektorlog.gps.util.AppShortcutsManager
import com.vektorlog.gps.util.FormatUtils
import com.vektorlog.gps.util.ShortcutAction
import com.vektorlog.gps.widget.VektorLogGlanceWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max

/**
 * Android 14-16 compliant `foregroundServiceType="location"` super-tracking service.
 * Combines pure Android SDK GNSS (`LocationManager` + `GnssStatus.Callback` L1/L5),
 * hardware Barometer (`TYPE_PRESSURE`), 2D Kalman anti-drift filter, Auto-Pause/Auto-Split,
 * Low Battery Guard, Geofence alerts, Floating HUD, and crash-safe Room persistence.
 */
class LocationTrackerService : LifecycleService(), LocationListenerCompat, SensorEventListener {

    private val container by lazy { (application as VektorLogApp).container }
    private val repository by lazy { container.trackingRepository }
    private val settingsRepository by lazy { container.settingsRepository }

    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var floatingHud: FloatingTrackHudOverlay
    private lateinit var audioCueCoach: AudioCueCoach

    private val stateMutex = Mutex()
    private val pointFilter = TrackPointFilter()
    private val barometerEngine = BarometerAltitudeEngine()
    private val guardEngine = TrackingGuardEngine()
    private val geofenceEngine = GeofenceEngine()

    @Volatile
    private var currentSettings: VektorLogSettings = VektorLogSettings()
    @Volatile
    private var activeTrack: TrackEntity? = null
    @Volatile
    private var currentIntervalMs: Long = 5_000L
    @Volatile
    private var lastBarometerHpa: Float? = null
    private var lastBaroUiEmitMs: Long = 0L
    private var lastFixTimeMs: Long = 0L
    private var lastGpsFixTimeMs: Long = 0L
    @Volatile
    private var isManualPaused: Boolean = false
    private var outlierCount: Int = 0
    private var trackDistanceM: Double = 0.0
    private var trackMovingMs: Long = 0L
    private var trackGainM: Double = 0.0
    private var trackLossM: Double = 0.0
    private var trackMaxSpeedMps: Float = 0f
    private var trackPointCount: Int = 0
    private var startLat: Double? = null
    private var startLon: Double? = null
    private var startAlt: Double? = null
    private var gnssRegistered = false
    private var locationRegistered = false
    private var isForegroundStarted = false
    private var timerJob: Job? = null
    private var lastMetadataFlushMs: Long = 0L
    @Volatile
    private var lastNotificationRefreshMs: Long = 0L
    private var lastWidgetPushMs: Long = 0L
    private var lastAnnouncedSplitDistanceM: Double = 0.0
    private var lastAnnouncedSplitTimeMs: Long = 0L
    private var lastAnnouncedSplitMovingMs: Long = 0L
    private var lastSplitStepM: Double = 0.0
    private var lastAudioCuesEnabled: Boolean = false
    private var lastOffRouteAlertMs: Long = 0L
    private var lastGhostTrackId: Long? = null
    private var lastGhostPointsRef: List<TrackPointEntity>? = null
    private var lastGhostProgressDistM: Double? = null

    private fun resetGhostTrackingState() {
        lastGhostTrackId = null
        lastGhostPointsRef = null
        lastGhostProgressDistM = null
        lastOffRouteAlertMs = 0L
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    private fun localizedString(resId: Int, vararg formatArgs: Any): String {
        val ctx = AppLocaleManager.wrapContext(this)
        return if (formatArgs.isEmpty()) ctx.getString(resId) else ctx.getString(resId, *formatArgs)
    }

    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onFirstFix(ttffMillis: Int) {
            val prev = repository.gnssSnapshot.value
            repository.updateGnssSnapshot(prev.copy(ttffMs = ttffMillis, updatedAtMs = System.currentTimeMillis()))
        }

        override fun onSatelliteStatusChanged(status: GnssStatus) {
            val count = status.satelliteCount
            val list = ArrayList<SatelliteInfo>(count)
            var used = 0
            var cn0Sum = 0f
            var cn0Count = 0
            var l5Count = 0

            for (i in 0 until count) {
                val usedInFix = status.usedInFix(i)
                val cn0 = status.getCn0DbHz(i)
                val carrierFreq = if (status.hasCarrierFrequencyHz(i)) {
                    status.getCarrierFrequencyHz(i)
                } else {
                    null
                }
                // L5 (GPS 1176.45 MHz) / E5a (Galileo 1176.45 MHz) / B2a (BeiDou 1176.45 MHz)
                val isL5 = carrierFreq != null && carrierFreq in 1_160_000_000f..1_215_000_000f
                if (isL5) l5Count++
                if (usedInFix) used++
                if (cn0 > 0f) {
                    cn0Sum += cn0
                    cn0Count++
                }
                list.add(
                    SatelliteInfo(
                        svid = status.getSvid(i),
                        constellation = mapConstellation(status.getConstellationType(i)),
                        azimuthDeg = status.getAzimuthDegrees(i),
                        elevationDeg = status.getElevationDegrees(i),
                        cn0DbHz = cn0,
                        usedInFix = usedInFix,
                        hasEphemeris = status.hasEphemerisData(i),
                        hasAlmanac = status.hasAlmanacData(i),
                        carrierFrequencyHz = carrierFreq,
                        isDualFrequencyL5 = isL5
                    )
                )
            }

            val avgCn0 = if (cn0Count > 0) cn0Sum / cn0Count else 0f
            val grade = when {
                used >= 14 && l5Count >= 2 && avgCn0 >= 30f -> "A+"
                used >= 10 && avgCn0 >= 26f -> "A"
                used >= 7 && avgCn0 >= 22f -> "B"
                used >= 4 -> "C"
                else -> "D"
            }

            val dop = GnssGeometryEngine.computeDop(list)

            repository.updateGnssSnapshot(
                GnssSnapshot(
                    satellites = list,
                    totalVisible = count,
                    usedInFix = used,
                    avgCn0DbHz = avgCn0,
                    l5DualBandCount = l5Count,
                    ttffMs = repository.gnssSnapshot.value.ttffMs,
                    hdop = if (dop.isValid) dop.hdop else null,
                    vdop = if (dop.isValid) dop.vdop else null,
                    pdop = if (dop.isValid) dop.pdop else null,
                    qualityGrade = grade,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        floatingHud = FloatingTrackHudOverlay(this)
        audioCueCoach = AudioCueCoach(this)

        createNotificationChannels()
        repository.setServiceRunning(true)

        lifecycleScope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                val profileChanged = settings.trackingProfile != currentSettings.trackingProfile ||
                    settings.customIntervalMs != currentSettings.customIntervalMs ||
                    settings.customMinDistanceM != currentSettings.customMinDistanceM
                val unitsChanged = settings.unitSystem != currentSettings.unitSystem
                currentSettings = settings
                if (settings.audioSplitCuesEnabled) {
                    audioCueCoach.ensureInitialized()
                }
                syncFloatingHud(settings)
                if (profileChanged && (locationRegistered || activeTrack != null)) {
                    currentIntervalMs = settings.effectiveIntervalMs()
                    reregisterLocationUpdates()
                }
                if (unitsChanged && isForegroundStarted) {
                    updateNotification()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val action = intent?.action ?: ACTION_START

        if (action == ACTION_STOP && activeTrack == null && !isForegroundStarted) {
            repository.setTrackingState(TrackingState.IDLE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!hasLocationPermission()) {
            // Avoid Android 8+ ForegroundServiceDidNotStartInTimeException if invoked via startForegroundService
            runCatching { startForegroundCompat() }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForegroundStarted = false
            repository.setTrackingState(TrackingState.IDLE)
            stopSelf()
            return START_NOT_STICKY
        }

        // Promote immediately to Foreground Service within Android 14-16 5s SLA
        val promoted = runCatching { startForegroundCompat() }.isSuccess
        if (!promoted) {
            repository.setTrackingState(TrackingState.IDLE)
            stopSelf()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_START -> {
                val trackName = intent?.getStringExtra(EXTRA_TRACK_NAME)
                val (resumeExisting, allowCreateNew) = resolveStartCommandResumePolicy(
                    hasIntent = intent != null,
                    extraResumeExisting = intent?.getBooleanExtra(EXTRA_RESUME_EXISTING, false) ?: false
                )
                lifecycleScope.launch {
                    beginTracking(
                        customName = trackName,
                        resumeExisting = resumeExisting,
                        allowCreateNew = allowCreateNew
                    )
                }
            }
            ACTION_PAUSE -> {
                lifecycleScope.launch {
                    stateMutex.withLock {
                        if (activeTrack == null) {
                            withContext(Dispatchers.Main.immediate) { stopSelfSafely() }
                            return@withLock
                        }
                        isManualPaused = true
                        repository.setTrackingState(TrackingState.PAUSED)
                        withContext(Dispatchers.Main.immediate) { updateNotification() }
                        VektorLogTileService.requestTileSync(this@LocationTrackerService)
                        VektorLogGlanceWidget.updateAll(this@LocationTrackerService)
                    }
                }
            }
            ACTION_RESUME -> {
                lifecycleScope.launch {
                    stateMutex.withLock {
                        if (activeTrack == null) {
                            withContext(Dispatchers.Main.immediate) { stopSelfSafely() }
                            return@withLock
                        }
                        isManualPaused = false
                        repository.setTrackingState(TrackingState.RECORDING)
                        withContext(Dispatchers.Main.immediate) { updateNotification() }
                        VektorLogTileService.requestTileSync(this@LocationTrackerService)
                        VektorLogGlanceWidget.updateAll(this@LocationTrackerService)
                    }
                }
            }
            ACTION_REFRESH_LOCALE -> {
                createNotificationChannels()
                audioCueCoach.applyCurrentLocale()
                if (activeTrack == null && !isForegroundStarted) {
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
                updateNotification()
                VektorLogTileService.requestTileSync(this)
                lifecycleScope.launch { VektorLogGlanceWidget.updateAll(this@LocationTrackerService) }
            }
            ACTION_DROP_WAYPOINT -> {
                val categoryName = intent?.getStringExtra(EXTRA_WAYPOINT_CATEGORY)
                val cat = categoryName?.let { runCatching { WaypointCategory.valueOf(it) }.getOrNull() }
                    ?: WaypointCategory.POI
                val title = intent?.getStringExtra(EXTRA_WAYPOINT_TITLE)
                lifecycleScope.launch {
                    dropQuickWaypoint(cat, title)
                    if (activeTrack == null) {
                        stopSelfSafely()
                    }
                }
            }
            ACTION_HIDE_HUD -> {
                floatingHud.hide()
                lifecycleScope.launch { settingsRepository.setFloatingHud(enabled = false) }
            }
            ACTION_STOP -> {
                lifecycleScope.launch {
                    stopAndFinalizeTracking()
                }
            }
        }

        return START_STICKY
    }

    private fun stopSelfSafely() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        isForegroundStarted = false
        stopSelf()
    }

    private suspend fun beginTracking(
        customName: String?,
        resumeExisting: Boolean,
        allowCreateNew: Boolean = true
    ) = stateMutex.withLock {
        currentSettings = settingsRepository.getCurrentSettings()
        if (activeTrack == null) {
            val recovered = if (resumeExisting) repository.recoverOrResumeActiveTrack() else null
            if (recovered != null) {
                val (track, pts) = recovered
                val analytics = TrackAnalyticsEngine.analyzeTrack(track, pts)
                activeTrack = track
                pointFilter.reset()
                barometerEngine.reset()
                guardEngine.reset()
                geofenceEngine.reset()
                outlierCount = 0
                lastFixTimeMs = 0L
                lastGpsFixTimeMs = 0L
                lastMetadataFlushMs = 0L
                trackDistanceM = analytics.distanceMeters
                trackMovingMs = analytics.movingDurationMs
                trackGainM = analytics.elevationGainM
                trackLossM = analytics.elevationLossM
                trackMaxSpeedMps = analytics.maxSpeedMps
                trackPointCount = pts.size
                val stepM = currentSettings.audioSplitIntervalMeters.coerceAtLeast(250).toDouble()
                lastAnnouncedSplitDistanceM = kotlin.math.floor(analytics.distanceMeters / stepM) * stepM
                lastAnnouncedSplitTimeMs = pts.lastOrNull()?.timestampMs ?: track.startedAtMs
                lastAnnouncedSplitMovingMs = analytics.movingDurationMs
                lastSplitStepM = stepM
                lastAudioCuesEnabled = currentSettings.audioSplitCuesEnabled
                resetGhostTrackingState()
                startLat = track.startLat ?: pts.firstOrNull()?.latitude
                startLon = track.startLon ?: pts.firstOrNull()?.longitude
                startAlt = pts.firstOrNull()?.altitudeM
                val lastPt = pts.lastOrNull()
                if (lastPt != null) {
                    pointFilter.seedFromLastPoint(lastPt.latitude, lastPt.longitude, lastPt.timestampMs, lastPt.accuracyM)
                    barometerEngine.seedFromLastAltitude(lastPt.altitudeM)
                    lastFixTimeMs = lastPt.timestampMs
                    repository.updateLiveTelemetry(
                        LiveLocationTelemetry(
                            hasFix = true,
                            latitude = lastPt.latitude,
                            longitude = lastPt.longitude,
                            altitudeM = lastPt.altitudeM,
                            barometricAltitudeM = lastPt.barometricAltitudeM,
                            speedMps = lastPt.speedMps,
                            bearingDeg = lastPt.bearingDeg,
                            accuracyM = lastPt.accuracyM,
                            gradePercent = lastPt.gradePercent,
                            transportMode = lastPt.transportMode,
                            provider = lastPt.provider,
                            batteryPercent = readBatteryPercent(),
                            activeTrackId = track.id,
                            activeTrackName = track.name,
                            pointCount = pts.size,
                            distanceMeters = analytics.distanceMeters,
                            movingDurationMs = analytics.movingDurationMs,
                            totalDurationMs = (System.currentTimeMillis() - track.startedAtMs).coerceAtLeast(0L),
                            elevationGainM = analytics.elevationGainM,
                            elevationLossM = analytics.elevationLossM,
                            maxSpeedMps = analytics.maxSpeedMps,
                            avgSpeedMps = analytics.avgSpeedMovingMps,
                            startLatitude = startLat,
                            startLongitude = startLon,
                            startAltitudeM = startAlt,
                            batteryStartPct = track.batteryStartPct,
                            activeIntervalMs = currentSettings.effectiveIntervalMs(),
                            timestampMs = lastPt.timestampMs
                        )
                    )
                } else {
                    repository.updateLiveTelemetry(
                        repository.liveTelemetry.value.copy(
                            activeTrackId = track.id,
                            activeTrackName = track.name,
                            pointCount = 0,
                            distanceMeters = 0.0,
                            movingDurationMs = 0L,
                            totalDurationMs = (System.currentTimeMillis() - track.startedAtMs).coerceAtLeast(0L),
                            batteryPercent = readBatteryPercent(),
                            batteryStartPct = track.batteryStartPct,
                            activeIntervalMs = currentSettings.effectiveIntervalMs()
                        )
                    )
                }
            } else if (!allowCreateNew) {
                repository.setTrackingState(TrackingState.IDLE)
                withContext(Dispatchers.Main.immediate) {
                    stopSelfSafely()
                }
                return@withLock
            } else {
                pointFilter.reset()
                barometerEngine.reset()
                guardEngine.reset()
                geofenceEngine.reset()
                outlierCount = 0
                trackDistanceM = 0.0
                trackMovingMs = 0L
                trackGainM = 0.0
                trackLossM = 0.0
                trackMaxSpeedMps = 0f
                trackPointCount = 0
                lastAnnouncedSplitDistanceM = 0.0
                lastAnnouncedSplitTimeMs = System.currentTimeMillis()
                lastAnnouncedSplitMovingMs = 0L
                lastSplitStepM = currentSettings.audioSplitIntervalMeters.coerceAtLeast(250).toDouble()
                lastAudioCuesEnabled = currentSettings.audioSplitCuesEnabled
                resetGhostTrackingState()
                lastFixTimeMs = 0L
                lastGpsFixTimeMs = 0L
                lastMetadataFlushMs = 0L
                startLat = null
                startLon = null
                startAlt = null

                val batt = readBatteryPercent()
                val newTrack = repository.startNewTrack(
                    profileName = currentSettings.trackingProfile.name,
                    batteryPercent = batt,
                    customName = customName
                )
                activeTrack = newTrack
                val prev = repository.liveTelemetry.value
                repository.updateLiveTelemetry(
                    LiveLocationTelemetry(
                        hasFix = false,
                        latitude = prev.latitude,
                        longitude = prev.longitude,
                        altitudeM = prev.altitudeM,
                        batteryPercent = batt,
                        activeTrackId = newTrack.id,
                        activeTrackName = newTrack.name,
                        pointCount = 0,
                        distanceMeters = 0.0,
                        movingDurationMs = 0L,
                        totalDurationMs = 0L,
                        elevationGainM = 0.0,
                        elevationLossM = 0.0,
                        maxSpeedMps = 0f,
                        avgSpeedMps = 0f,
                        filteredOutliers = 0,
                        startLatitude = null,
                        startLongitude = null,
                        startAltitudeM = null,
                        batteryStartPct = newTrack.batteryStartPct,
                        isAutoPaused = false,
                        lowBatteryDowngraded = false,
                        activeIntervalMs = currentSettings.effectiveIntervalMs(),
                        timestampMs = newTrack.startedAtMs
                    )
                )
            }
        }

        isManualPaused = false
        repository.setTrackingState(TrackingState.RECORDING)
        currentIntervalMs = currentSettings.effectiveIntervalMs()

        withContext(Dispatchers.Main.immediate) {
            registerSensors()
            registerGnssCallback()
            reregisterLocationUpdates()
            startDurationTicker()
            syncFloatingHud(currentSettings)
            updateNotification()
        }
        VektorLogTileService.requestTileSync(this)
        VektorLogGlanceWidget.updateAll(this)
    }

    private suspend fun stopAndFinalizeTracking() = stateMutex.withLock {
        stopAndFinalizeTrackingLocked()
    }

    private suspend fun stopAndFinalizeTrackingLocked() {
        withContext(Dispatchers.Main.immediate) {
            unregisterSensors()
            unregisterLocationUpdates()
            unregisterGnssCallback()
            timerJob?.cancel()
            floatingHud.hide()
        }

        activeTrack?.let { track ->
            repository.finalizeActiveTrack(track.id, readBatteryPercent())
        }
        activeTrack = null
        resetGhostTrackingState()
        repository.setTrackingState(TrackingState.IDLE)
        repository.updateGhostRouteStatus(null)
        repository.updateLiveTelemetry(
            repository.liveTelemetry.value.copy(
                activeTrackId = null,
                activeTrackName = "",
                isAutoPaused = false
            )
        )
        VektorLogTileService.requestTileSync(this)
        VektorLogGlanceWidget.updateAll(this)
        withContext(Dispatchers.Main.immediate) {
            ServiceCompat.stopForeground(this@LocationTrackerService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            isForegroundStarted = false
            stopSelf()
        }
    }

    private fun startDurationTicker() {
        timerJob?.cancel()
        timerJob = lifecycleScope.launch {
            while (true) {
                delay(1_000L)
                val track = activeTrack ?: continue
                val now = System.currentTimeMillis()
                val totalDur = (now - track.startedAtMs).coerceAtLeast(0L)
                val cur = repository.liveTelemetry.value
                repository.updateLiveTelemetry(
                    cur.copy(
                        activeTrackId = track.id,
                        activeTrackName = track.name,
                        totalDurationMs = totalDur,
                        batteryPercent = readBatteryPercent()
                    )
                )
                if (isForegroundStarted && now - lastNotificationRefreshMs >= 5_000L) {
                    updateNotification()
                }
                if (now - lastWidgetPushMs > 15_000L) {
                    lastWidgetPushMs = now
                    VektorLogGlanceWidget.updateAll(this@LocationTrackerService)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun reregisterLocationUpdates() {
        unregisterLocationUpdates()
        if (!hasLocationPermission()) return

        val hasFine = hasFineLocationPermission(this)
        val minDist = currentSettings.effectiveMinDistanceM()
        val profile = currentSettings.trackingProfile
        val gpsEnabled = hasFine && runCatching {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)
        val fusedAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && runCatching {
            locationManager.allProviders.contains(LocationManager.FUSED_PROVIDER)
        }.getOrDefault(false)
        val networkEnabled = runCatching {
            locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(false)

        var plan = buildProviderRegistrationPlan(
            hasFinePermission = hasFine,
            gpsEnabled = gpsEnabled,
            fusedAvailable = fusedAvailable,
            networkEnabled = networkEnabled,
            preferGpsOnly = profile.preferGpsOnly,
            baseIntervalMs = currentIntervalMs,
            baseMinDistanceM = minDist
        )

        var gpsRegistered = false
        if (plan.useGps) {
            gpsRegistered = runCatching {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    currentIntervalMs,
                    minDist,
                    this,
                    Looper.getMainLooper()
                )
                true
            }.getOrDefault(false)
            if (!gpsRegistered) {
                // GPS registration failed at runtime: re-plan with fallback enabled
                plan = buildProviderRegistrationPlan(
                    hasFinePermission = hasFine,
                    gpsEnabled = false,
                    fusedAvailable = fusedAvailable,
                    networkEnabled = networkEnabled,
                    preferGpsOnly = profile.preferGpsOnly,
                    baseIntervalMs = currentIntervalMs,
                    baseMinDistanceM = minDist
                )
            }
        }

        var fallbackRegistered = false
        if (plan.useFused && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            fallbackRegistered = runCatching {
                locationManager.requestLocationUpdates(
                    LocationManager.FUSED_PROVIDER,
                    plan.fusedIntervalMs,
                    minDist,
                    this,
                    Looper.getMainLooper()
                )
                true
            }.getOrDefault(false)
        }
        if (!fallbackRegistered && (plan.useNetwork || (plan.useFused && networkEnabled))) {
            fallbackRegistered = runCatching {
                locationManager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    plan.networkIntervalMs,
                    plan.networkMinDistanceM,
                    this,
                    Looper.getMainLooper()
                )
                true
            }.getOrDefault(false)
        }

        locationRegistered = gpsRegistered || fallbackRegistered
    }

    private fun unregisterLocationUpdates() {
        if (locationRegistered) {
            runCatching { locationManager.removeUpdates(this) }
            locationRegistered = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerGnssCallback() {
        if (gnssRegistered || !hasFineLocationPermission(this)) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                locationManager.registerGnssStatusCallback(mainExecutor, gnssCallback)
            } else {
                @Suppress("DEPRECATION")
                locationManager.registerGnssStatusCallback(gnssCallback)
            }
            gnssRegistered = true
        }
    }

    private fun unregisterGnssCallback() {
        if (gnssRegistered) {
            runCatching { locationManager.unregisterGnssStatusCallback(gnssCallback) }
            gnssRegistered = false
        }
    }

    private fun registerSensors() {
        val barometer = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)
        if (barometer != null) {
            sensorManager.registerListener(this, barometer, SensorManager.SENSOR_DELAY_NORMAL)
            repository.updateBarometerSnapshot(
                repository.barometerSnapshot.value.copy(available = true)
            )
        } else {
            repository.updateBarometerSnapshot(BarometerSnapshot(available = false))
        }
    }

    private fun unregisterSensors() {
        runCatching { sensorManager.unregisterListener(this) }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_PRESSURE) {
            val hpa = event.values.firstOrNull() ?: return
            lastBarometerHpa = hpa
            val now = System.currentTimeMillis()
            // Throttle UI/history work to <= 1 Hz instead of 5-25 Hz raw hardware sensor stream
            if (now - lastBaroUiEmitMs < 1_000L) return
            lastBaroUiEmitMs = now
            val trend = barometerEngine.recordPressureSample(now, hpa)
            val baroAlt = barometerEngine.pressureToAltitudeM(hpa)
            repository.updateBarometerSnapshot(
                BarometerSnapshot(
                    available = true,
                    pressureHpa = hpa,
                    barometricAltitudeM = baroAlt,
                    seaLevelPressureHpa = barometerEngine.currentSeaLevelPressureHpa(),
                    trendHpaPerHour = trend.hpaPerHour,
                    stormWarning = trend.stormWarning,
                    updatedAtMs = now
                )
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onProviderEnabled(provider: String) {
        if (activeTrack != null || locationRegistered) {
            reregisterLocationUpdates()
        }
    }

    override fun onProviderDisabled(provider: String) {
        if (activeTrack != null || locationRegistered) {
            reregisterLocationUpdates()
        }
    }

    override fun onLocationChanged(location: Location) {
        val now = if (location.time > 0L) location.time else System.currentTimeMillis()
        val vertAcc = if (location.hasVerticalAccuracy()) {
            location.verticalAccuracyMeters
        } else {
            null
        }
        val rawFix = RawGpsFix(
            timestampMs = now,
            latitude = location.latitude,
            longitude = location.longitude,
            altitudeM = location.altitude,
            speedMps = if (location.hasSpeed()) location.speed else 0f,
            bearingDeg = if (location.hasBearing()) location.bearing else 0f,
            accuracyM = if (location.hasAccuracy()) location.accuracy else 20f,
            verticalAccuracyM = vertAcc,
            provider = location.provider ?: "gps"
        )

        lifecycleScope.launch(Dispatchers.Default) {
            stateMutex.withLock {
                handleIncomingFixLocked(rawFix)
            }
        }
    }

    private suspend fun handleIncomingFixLocked(fix: RawGpsFix) {
        if (activeTrack == null) return
        // Prefer pure GPS fixes when GPS is actively locking; suppress interleaved secondary provider jitter
        val isPrimaryGps = fix.provider.equals(LocationManager.GPS_PROVIDER, ignoreCase = true)
        if (isPrimaryGps) {
            lastGpsFixTimeMs = fix.timestampMs
        } else if (lastGpsFixTimeMs > 0L && fix.timestampMs - lastGpsFixTimeMs < 8_000L) {
            return
        }

        val settings = currentSettings
        val batteryPct = readBatteryPercent()
        val isCharging = isDeviceCharging()

        // Always update basic live preview coordinates even if paused
        val prevTelemetry = repository.liveTelemetry.value
        val gnss = repository.gnssSnapshot.value

        if (isManualPaused) {
            repository.updateLiveTelemetry(
                prevTelemetry.copy(
                    hasFix = true,
                    latitude = fix.latitude,
                    longitude = fix.longitude,
                    altitudeM = fix.altitudeM,
                    speedMps = fix.speedMps,
                    bearingDeg = fix.bearingDeg,
                    accuracyM = fix.accuracyM,
                    batteryPercent = batteryPct,
                    timestampMs = fix.timestampMs
                )
            )
            return
        }

        val guard = guardEngine.evaluate(
            timestampMs = fix.timestampMs,
            speedMps = fix.speedMps,
            batteryPercent = batteryPct,
            isCharging = isCharging,
            profile = settings.trackingProfile,
            baseIntervalMs = settings.effectiveIntervalMs(),
            autoPauseEnabled = settings.autoPauseEnabled,
            autoPauseSpeedMps = settings.autoPauseSpeedMps,
            autoPauseDelaySec = settings.autoPauseDelaySec,
            autoSplitGapMinutes = settings.autoSplitGapMinutes,
            lowBatteryGuardEnabled = settings.lowBatteryGuardEnabled,
            lowBatterySaverPct = settings.lowBatterySaverPct,
            lowBatteryStopPct = settings.lowBatteryStopPct
        )

        if (guard.shouldStopForCriticalBattery) {
            postAlertNotification(
                title = localizedString(R.string.notif_low_battery_stop_title),
                body = localizedString(R.string.notif_low_battery_stop_body, batteryPct)
            )
            stopAndFinalizeTrackingLocked()
            return
        }

        // Adjust sampling interval dynamically if significantly different
        if (kotlin.math.abs(guard.recommendedIntervalMs - currentIntervalMs) >= 2_000L) {
            currentIntervalMs = guard.recommendedIntervalMs
            lifecycleScope.launch(Dispatchers.Main) { reregisterLocationUpdates() }
        }

        // Auto-split into a fresh track after a long idle gap
        if (guard.shouldAutoSplit && activeTrack != null && trackPointCount >= 2) {
            val oldTrack = activeTrack!!
            repository.finalizeActiveTrack(oldTrack.id, batteryPct)
            pointFilter.reset()
            barometerEngine.reset()
            outlierCount = 0
            trackDistanceM = 0.0
            trackMovingMs = 0L
            trackGainM = 0.0
            trackLossM = 0.0
            trackMaxSpeedMps = 0f
            trackPointCount = 0
            lastAnnouncedSplitDistanceM = 0.0
            lastAnnouncedSplitTimeMs = fix.timestampMs
            lastAnnouncedSplitMovingMs = 0L
            lastSplitStepM = settings.audioSplitIntervalMeters.coerceAtLeast(250).toDouble()
            lastAudioCuesEnabled = settings.audioSplitCuesEnabled
            resetGhostTrackingState()
            repository.updateGhostRouteStatus(null)
            lastFixTimeMs = 0L
            lastGpsFixTimeMs = 0L
            lastMetadataFlushMs = 0L
            startLat = null
            startLon = null
            startAlt = null
            val splitTrack = repository.startNewTrack(
                profileName = settings.trackingProfile.name,
                batteryPercent = batteryPct
            )
            activeTrack = splitTrack
            repository.updateLiveTelemetry(
                LiveLocationTelemetry(
                    hasFix = false,
                    latitude = fix.latitude,
                    longitude = fix.longitude,
                    altitudeM = fix.altitudeM,
                    accuracyM = fix.accuracyM,
                    batteryPercent = batteryPct,
                    activeTrackId = splitTrack.id,
                    activeTrackName = splitTrack.name,
                    pointCount = 0,
                    distanceMeters = 0.0,
                    movingDurationMs = 0L,
                    totalDurationMs = 0L,
                    elevationGainM = 0.0,
                    elevationLossM = 0.0,
                    maxSpeedMps = 0f,
                    avgSpeedMps = 0f,
                    filteredOutliers = 0,
                    startLatitude = null,
                    startLongitude = null,
                    startAltitudeM = null,
                    batteryStartPct = splitTrack.batteryStartPct,
                    isAutoPaused = guard.shouldAutoPause,
                    lowBatteryDowngraded = guard.shouldDowngradeToBatterySaver,
                    activeIntervalMs = currentIntervalMs,
                    timestampMs = fix.timestampMs
                )
            )
        }

        val nextTrackingState = if (guard.shouldAutoPause) TrackingState.AUTO_PAUSED else TrackingState.RECORDING
        val stateChanged = repository.trackingState.value != nextTrackingState
        repository.setTrackingState(nextTrackingState)
        if (stateChanged) {
            VektorLogTileService.requestTileSync(this)
            lifecycleScope.launch { VektorLogGlanceWidget.updateAll(this@LocationTrackerService) }
        }

        val filterConfig = FilterConfig(
            maxAccuracyMeters = settings.effectiveMaxAccuracyM(),
            kalmanEnabled = settings.kalmanFilterEnabled,
            antiDriftEnabled = settings.antiDriftEnabled,
            minDistanceMeters = if (guard.shouldAutoPause) 15f else 0f
        )

        val decision = pointFilter.process(fix, filterConfig)
        if (decision is FilterDecision.Rejected) {
            if (decision.reason != RejectionReason.NON_MONOTONIC_TIME) {
                outlierCount++
            }
            val latestTelemetry = repository.liveTelemetry.value
            repository.updateLiveTelemetry(
                latestTelemetry.copy(
                    hasFix = true,
                    accuracyM = fix.accuracyM,
                    filteredOutliers = outlierCount,
                    isAutoPaused = guard.shouldAutoPause,
                    lowBatteryDowngraded = guard.shouldDowngradeToBatterySaver,
                    activeIntervalMs = currentIntervalMs,
                    batteryPercent = batteryPct
                )
            )
            return
        }

        val accepted = decision as FilterDecision.Accepted
        val elevDelta = barometerEngine.updateElevation(
            gpsAltitudeM = fix.altitudeM,
            verticalAccuracyM = fix.verticalAccuracyM,
            pressureHpa = lastBarometerHpa,
            horizontalDistanceM = accepted.distanceFromPreviousM,
            useBarometerFusion = settings.barometerFusionEnabled
        )

        val track = activeTrack ?: return
        val dtFromLast = if (lastFixTimeMs > 0L) (fix.timestampMs - lastFixTimeMs).coerceIn(0L, 120_000L) else 0L
        lastFixTimeMs = fix.timestampMs

        if (startLat == null) {
            startLat = accepted.latitude
            startLon = accepted.longitude
            startAlt = elevDelta.fusedAltitudeM
        }

        trackDistanceM += accepted.distanceFromPreviousM
        if (accepted.speedMps >= settings.autoPauseSpeedMps) {
            trackMovingMs += dtFromLast
        }
        trackGainM += elevDelta.gainAddedM
        trackLossM += elevDelta.lossAddedM
        if (accepted.speedMps > trackMaxSpeedMps && accepted.speedMps < 350f) {
            trackMaxSpeedMps = accepted.speedMps
        }
        trackPointCount++

        val mode = ActivityModeClassifier.classifyInstant(accepted.speedMps, elevDelta.fusedAltitudeM)
        val gapSpeedMps = BiomechanicsAnalyticsEngine.gradeAdjustedSpeedMps(accepted.speedMps, elevDelta.gradePercent)

        val pointEntity = TrackPointEntity(
            trackId = track.id,
            timestampMs = fix.timestampMs,
            latitude = accepted.latitude,
            longitude = accepted.longitude,
            rawLatitude = accepted.rawLatitude,
            rawLongitude = accepted.rawLongitude,
            altitudeM = elevDelta.fusedAltitudeM,
            barometricAltitudeM = lastBarometerHpa?.let { barometerEngine.pressureToAltitudeM(it) },
            speedMps = accepted.speedMps,
            bearingDeg = fix.bearingDeg,
            accuracyM = fix.accuracyM,
            verticalAccuracyM = fix.verticalAccuracyM,
            satellitesUsed = gnss.usedInFix,
            gradePercent = elevDelta.gradePercent,
            transportMode = mode,
            provider = fix.provider,
            batteryPercent = batteryPct
        )

        // Crash-safe immediate persistence to Room SQLite
        repository.persistPoint(pointEntity)

        val totalDur = (fix.timestampMs - track.startedAtMs).coerceAtLeast(1_000L)
        val avgSpd = if (trackMovingMs > 1_000L) {
            (trackDistanceM / (trackMovingMs / 1000.0)).toFloat()
        } else {
            (trackDistanceM / (totalDur / 1000.0)).toFloat()
        }

        val liveTelemetry = LiveLocationTelemetry(
            hasFix = true,
            latitude = accepted.latitude,
            longitude = accepted.longitude,
            altitudeM = elevDelta.fusedAltitudeM,
            barometricAltitudeM = pointEntity.barometricAltitudeM,
            speedMps = accepted.speedMps,
            bearingDeg = fix.bearingDeg,
            accuracyM = fix.accuracyM,
            verticalAccuracyM = fix.verticalAccuracyM,
            gradePercent = elevDelta.gradePercent,
            gradeAdjustedSpeedMps = gapSpeedMps,
            transportMode = mode,
            provider = fix.provider,
            batteryPercent = batteryPct,
            activeTrackId = track.id,
            activeTrackName = track.name,
            pointCount = trackPointCount,
            distanceMeters = trackDistanceM,
            movingDurationMs = trackMovingMs,
            totalDurationMs = totalDur,
            elevationGainM = trackGainM,
            elevationLossM = trackLossM,
            maxSpeedMps = trackMaxSpeedMps,
            avgSpeedMps = avgSpd,
            filteredOutliers = outlierCount,
            startLatitude = startLat,
            startLongitude = startLon,
            startAltitudeM = startAlt,
            batteryStartPct = track.batteryStartPct,
            isAutoPaused = guard.shouldAutoPause,
            lowBatteryDowngraded = guard.shouldDowngradeToBatterySaver,
            activeIntervalMs = currentIntervalMs,
            timestampMs = fix.timestampMs
        )
        repository.updateLiveTelemetry(liveTelemetry)

        // Evaluate Active Ghost / Reference Route & Off-Route Guard
        val ghostTrack = repository.ghostTrack.value
        val ghostPoints = repository.ghostTrackPoints.value
        if (ghostTrack != null && ghostPoints.size >= 2) {
            if (lastGhostTrackId != ghostTrack.id || lastGhostPointsRef !== ghostPoints) {
                lastGhostTrackId = ghostTrack.id
                lastGhostPointsRef = ghostPoints
                lastOffRouteAlertMs = 0L
                lastGhostProgressDistM = if (trackDistanceM < 50.0) 0.0 else null
            }
            val ghostStatus = GhostRouteEngine.evaluate(
                ghostTrackId = ghostTrack.id,
                ghostTrackName = ghostTrack.name,
                referencePoints = ghostPoints,
                currentLat = accepted.latitude,
                currentLon = accepted.longitude,
                currentElapsedMs = totalDur,
                offRouteThresholdM = settings.offRouteAlertMeters.toDouble(),
                previousProgressDistM = lastGhostProgressDistM
            )
            if (ghostStatus != null && !ghostStatus.isOffRoute) {
                lastGhostProgressDistM = ghostStatus.progressDistanceM
            }
            repository.updateGhostRouteStatus(ghostStatus)
            if (ghostStatus != null && ghostStatus.isOffRoute && settings.offRouteAlertEnabled &&
                fix.timestampMs - lastOffRouteAlertMs >= 45_000L
            ) {
                lastOffRouteAlertMs = fix.timestampMs
                val distFormatted = FormatUtils.formatDistance(ghostStatus.offRouteDistanceM, settings.unitSystem)
                postAlertNotification(
                    title = localizedString(R.string.notif_off_route_title),
                    body = localizedString(R.string.notif_off_route_body, distFormatted, ghostTrack.name)
                )
                if (settings.audioSplitCuesEnabled) {
                    audioCueCoach.announceOffRoute(ghostStatus.offRouteDistanceM, settings.unitSystem)
                }
            }
        } else {
            resetGhostTrackingState()
            if (repository.ghostRouteStatus.value != null) {
                repository.updateGhostRouteStatus(null)
            }
        }

        // Trigger Hands-Free TTS Audio Split Cues on whole distance milestones
        if (settings.audioSplitCuesEnabled && settings.audioSplitIntervalMeters >= 250) {
            val stepM = settings.audioSplitIntervalMeters.toDouble()
            // Re-align split cursor cleanly if audio cues were just toggled ON or interval changed mid-track
            if (!lastAudioCuesEnabled || lastSplitStepM != stepM) {
                lastAudioCuesEnabled = true
                lastSplitStepM = stepM
                lastAnnouncedSplitDistanceM = kotlin.math.floor(trackDistanceM / stepM) * stepM
                lastAnnouncedSplitTimeMs = fix.timestampMs
                lastAnnouncedSplitMovingMs = trackMovingMs
            } else {
                val splitDecision = evaluateSplitCue(
                    trackDistanceM = trackDistanceM,
                    lastAnnouncedMilestoneM = lastAnnouncedSplitDistanceM,
                    stepM = stepM,
                    trackMovingMs = trackMovingMs,
                    lastAnnouncedMovingMs = lastAnnouncedSplitMovingMs,
                    nowMs = fix.timestampMs,
                    lastAnnouncedTimeMs = lastAnnouncedSplitTimeMs
                )
                if (splitDecision != null) {
                    lastAnnouncedSplitDistanceM = splitDecision.milestoneMeters
                    lastAnnouncedSplitMovingMs = trackMovingMs
                    lastAnnouncedSplitTimeMs = fix.timestampMs
                    audioCueCoach.announceSplit(
                        distanceMeters = splitDecision.milestoneMeters,
                        splitSpeedMps = splitDecision.splitSpeedMps,
                        elevationGainM = trackGainM,
                        unitSystem = settings.unitSystem
                    )
                }
            }
        } else {
            lastAudioCuesEnabled = false
        }

        // Evaluate Saved Places Geofences
        val places = repository.getAllPlaces()
        val geoEvents = geofenceEngine.evaluate(accepted.latitude, accepted.longitude, fix.timestampMs, places)
        for (ev in geoEvents) {
            repository.recordGeofenceEvent(ev)
            val matched = places.firstOrNull { it.id == ev.placeId }
            if (settings.geofenceAlertsEnabled && matched != null) {
                val notify = (ev.eventType == com.vektorlog.gps.data.model.GeofenceEventType.ENTER && matched.notifyOnEnter) ||
                    (ev.eventType == com.vektorlog.gps.data.model.GeofenceEventType.EXIT && matched.notifyOnExit)
                if (notify) {
                    val verb = if (ev.eventType == com.vektorlog.gps.data.model.GeofenceEventType.ENTER) {
                        localizedString(R.string.geofence_entered)
                    } else {
                        localizedString(R.string.geofence_exited)
                    }
                    postAlertNotification(
                        title = "${ev.placeName} • $verb",
                        body = FormatUtils.formatTime(ev.timestampMs)
                    )
                }
            }
        }

        // Flush updated summary metadata to Room periodically (every 10s)
        if (fix.timestampMs - lastMetadataFlushMs >= 10_000L) {
            lastMetadataFlushMs = fix.timestampMs
            val updatedTrack = track.copy(
                distanceMeters = trackDistanceM,
                movingDurationMs = trackMovingMs,
                totalDurationMs = totalDur,
                avgSpeedMps = avgSpd,
                maxSpeedMps = trackMaxSpeedMps,
                elevationGainM = trackGainM,
                elevationLossM = trackLossM,
                pointCount = trackPointCount,
                transportMode = mode,
                startLat = startLat,
                startLon = startLon,
                endLat = accepted.latitude,
                endLon = accepted.longitude,
                batteryEndPct = batteryPct
            )
            activeTrack = updatedTrack
            repository.updateTrack(updatedTrack)
        }

        floatingHud.update(liveTelemetry, gnss.usedInFix, settings.unitSystem)
        updateNotification()
    }

    @SuppressLint("MissingPermission")
    private suspend fun dropQuickWaypoint(category: WaypointCategory, customTitle: String?) = stateMutex.withLock {
        val t = repository.liveTelemetry.value
        val (lat, lon, alt) = if (t.hasFix) {
            Triple(t.latitude, t.longitude, t.altitudeM)
        } else {
            val lastLoc = getBestLastKnownLocation(this) ?: return@withLock
            Triple(lastLoc.latitude, lastLoc.longitude, lastLoc.altitude)
        }
        val title = customTitle?.takeIf { it.isNotBlank() } ?: when (category) {
            WaypointCategory.PARKING -> localizedString(R.string.waypoint_parked_car)
            else -> localizedString(R.string.waypoint_quick_pin)
        }
        repository.addWaypoint(
            latitude = lat,
            longitude = lon,
            altitudeM = alt,
            title = title,
            category = category,
            trackId = activeTrack?.id
        )
        postAlertNotification(title = title, body = String.format(Locale.US, "%.5f, %.5f", lat, lon))
    }

    private fun syncFloatingHud(settings: VektorLogSettings) {
        lifecycleScope.launch(Dispatchers.Main) {
            if (settings.floatingHudEnabled && activeTrack != null && floatingHud.canDrawOverlays()) {
                floatingHud.show(settings.floatingHudClickThrough)
            } else {
                floatingHud.hide()
            }
        }
    }

    private fun startForegroundCompat() {
        val notification = buildTrackingNotification()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                0
            }
        )
        isForegroundStarted = true
    }

    private fun updateNotification() {
        lastNotificationRefreshMs = System.currentTimeMillis()
        notificationManager.notify(NOTIFICATION_ID, buildTrackingNotification())
    }

    private fun buildTrackingNotification(): Notification {
        val telemetry = repository.liveTelemetry.value
        val state = repository.trackingState.value
        val units = currentSettings.unitSystem
        val sats = repository.gnssSnapshot.value.usedInFix

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stateLabel = when (state) {
            TrackingState.PAUSED -> localizedString(R.string.status_paused)
            TrackingState.AUTO_PAUSED -> localizedString(R.string.status_auto_paused)
            TrackingState.RECORDING -> localizedString(R.string.status_recording)
            TrackingState.IDLE -> localizedString(R.string.status_ready)
        }

        val title = "VektorLog • $stateLabel"
        val satLabel = AppLocaleManager.wrapContext(this).resources
            .getQuantityString(R.plurals.sat_short_fmt, sats, sats)
        val content = if (telemetry.hasFix) {
            "${FormatUtils.formatDistance(telemetry.distanceMeters, units)} • " +
                "${FormatUtils.formatSpeed(telemetry.speedMps, units)} • " +
                "${FormatUtils.formatDuration(telemetry.totalDurationMs)} • $satLabel"
        } else {
            localizedString(R.string.notif_acquiring_gnss)
        }

        val toggleAction = if (isManualPaused) ACTION_RESUME else ACTION_PAUSE
        val toggleTitle = if (isManualPaused) localizedString(R.string.action_resume) else localizedString(R.string.action_pause)

        val builder = NotificationCompat.Builder(this, CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_stat_vektorlog)
            .setContentTitle(title)
            .setContentText(content)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .addAction(0, toggleTitle, serviceActionPendingIntent(toggleAction, 101))
            .addAction(0, localizedString(R.string.action_pin), serviceActionPendingIntent(ACTION_DROP_WAYPOINT, 102))
            .addAction(0, localizedString(R.string.action_stop), serviceActionPendingIntent(ACTION_STOP, 103))

        if (floatingHud.isShowing()) {
            builder.addAction(0, localizedString(R.string.action_hide_hud), serviceActionPendingIntent(ACTION_HIDE_HUD, 104))
        }
        return builder.build()
    }

    private fun postAlertNotification(title: String, body: String) {
        val openIntent = PendingIntent.getActivity(
            this,
            200,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_vektorlog)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        notificationManager.notify((System.currentTimeMillis() % 10000).toInt() + 2000, n)
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, LocationTrackerService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannels() {
        val trackingChannel = NotificationChannel(
            CHANNEL_TRACKING,
            localizedString(R.string.notif_channel_tracking),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
            description = localizedString(R.string.notif_channel_tracking_desc)
        }
        val alertsChannel = NotificationChannel(
            CHANNEL_ALERTS,
            localizedString(R.string.notif_channel_alerts),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = localizedString(R.string.notif_channel_alerts_desc)
        }
        notificationManager.createNotificationChannel(trackingChannel)
        notificationManager.createNotificationChannel(alertsChannel)
    }

    private fun hasLocationPermission(): Boolean = hasLocationPermission(this)

    private fun readBatteryPercent(): Int {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return 100
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
    }

    private fun isDeviceCharging(): Boolean {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return false
        return bm.isCharging
    }

    private fun mapConstellation(raw: Int): GnssConstellation = when (raw) {
        GnssStatus.CONSTELLATION_GPS -> GnssConstellation.GPS
        GnssStatus.CONSTELLATION_GLONASS -> GnssConstellation.GLONASS
        GnssStatus.CONSTELLATION_GALILEO -> GnssConstellation.GALILEO
        GnssStatus.CONSTELLATION_BEIDOU -> GnssConstellation.BEIDOU
        GnssStatus.CONSTELLATION_QZSS -> GnssConstellation.QZSS
        GnssStatus.CONSTELLATION_SBAS -> GnssConstellation.SBAS
        GnssStatus.CONSTELLATION_IRNSS -> GnssConstellation.IRNSS
        else -> GnssConstellation.UNKNOWN
    }

    override fun onDestroy() {
        timerJob?.cancel()
        unregisterSensors()
        unregisterLocationUpdates()
        unregisterGnssCallback()
        floatingHud.hide()
        audioCueCoach.shutdown()
        resetGhostTrackingState()
        isForegroundStarted = false
        repository.setServiceRunning(false)
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_TRACKING = "vektorlog_tracking"
        const val CHANNEL_ALERTS = "vektorlog_alerts"
        const val NOTIFICATION_ID = 4101

        const val ACTION_START = "com.vektorlog.gps.ACTION_START"
        const val ACTION_PAUSE = "com.vektorlog.gps.ACTION_PAUSE"
        const val ACTION_RESUME = "com.vektorlog.gps.ACTION_RESUME"
        const val ACTION_STOP = "com.vektorlog.gps.ACTION_STOP"
        const val ACTION_DROP_WAYPOINT = "com.vektorlog.gps.ACTION_DROP_WAYPOINT"
        const val ACTION_HIDE_HUD = "com.vektorlog.gps.ACTION_HIDE_HUD"
        const val ACTION_REFRESH_LOCALE = "com.vektorlog.gps.ACTION_REFRESH_LOCALE"

        const val EXTRA_TRACK_NAME = "extra_track_name"
        const val EXTRA_RESUME_EXISTING = "extra_resume_existing"
        const val EXTRA_WAYPOINT_CATEGORY = "extra_waypoint_category"
        const val EXTRA_WAYPOINT_TITLE = "extra_waypoint_title"

        internal data class SplitCueDecision(
            val milestoneMeters: Double,
            val splitSpeedMps: Float
        )

        /**
         * Pure milestone split-cue evaluator using moving time (so pauses don't distort spoken pace)
         * and whole-interval floor alignment (so crash/reboot recovery fires on the exact next km/mi).
         */
        internal fun evaluateSplitCue(
            trackDistanceM: Double,
            lastAnnouncedMilestoneM: Double,
            stepM: Double,
            trackMovingMs: Long,
            lastAnnouncedMovingMs: Long,
            nowMs: Long,
            lastAnnouncedTimeMs: Long
        ): SplitCueDecision? {
            if (!trackDistanceM.isFinite() || stepM < 250.0) return null
            val currentMilestoneM = kotlin.math.floor(trackDistanceM / stepM) * stepM
            if (currentMilestoneM <= lastAnnouncedMilestoneM + 1e-6) return null
            val coveredSinceMilestone = (trackDistanceM - lastAnnouncedMilestoneM).coerceAtLeast(stepM)
            val movingDeltaMs = (trackMovingMs - lastAnnouncedMovingMs).coerceAtLeast(0L)
            val wallDeltaMs = (nowMs - lastAnnouncedTimeMs).coerceAtLeast(1_000L)
            val effectiveSec = ((if (movingDeltaMs >= 1_000L) movingDeltaMs else wallDeltaMs) / 1000.0)
                .coerceAtLeast(1.0)
            val speed = (coveredSinceMilestone / effectiveSec).toFloat().coerceIn(0f, 320f)
            return SplitCueDecision(milestoneMeters = currentMilestoneM, splitSpeedMps = speed)
        }

        internal data class ProviderRegistrationPlan(
            val useGps: Boolean,
            val useFused: Boolean,
            val useNetwork: Boolean,
            val fusedIntervalMs: Long,
            val networkIntervalMs: Long,
            val networkMinDistanceM: Float
        )

        /**
         * Determines `(resumeExisting, allowCreateNew)` for `onStartCommand`.
         * When Android restarts a `START_STICKY` service with a null intent, we MUST resume
         * the existing active track (and avoid creating a phantom empty track if none exists).
         */
        internal fun resolveStartCommandResumePolicy(
            hasIntent: Boolean,
            extraResumeExisting: Boolean
        ): Pair<Boolean, Boolean> {
            return if (!hasIntent) {
                true to false
            } else {
                extraResumeExisting to true
            }
        }

        /**
         * Pure provider selection planner preventing coarse-only or GPS-disabled deadlocks
         * on GPS-preferring profiles (`ULTRA_PRECISION`, `SPORT`).
         */
        internal fun buildProviderRegistrationPlan(
            hasFinePermission: Boolean,
            gpsEnabled: Boolean,
            fusedAvailable: Boolean,
            networkEnabled: Boolean,
            preferGpsOnly: Boolean,
            baseIntervalMs: Long,
            baseMinDistanceM: Float
        ): ProviderRegistrationPlan {
            val useGps = hasFinePermission && gpsEnabled
            val needFallback = !preferGpsOnly || !hasFinePermission || !useGps
            val useFused = needFallback && fusedAvailable
            val useNetwork = needFallback && !useFused && networkEnabled
            val fusedInterval = if (!useGps) baseIntervalMs else max(baseIntervalMs, 3_000L)
            val networkInterval = if (!useGps) baseIntervalMs else max(baseIntervalMs * 2, 10_000L)
            val networkMinDist = if (!useGps) baseMinDistanceM else max(baseMinDistanceM, 15f)
            return ProviderRegistrationPlan(
                useGps = useGps,
                useFused = useFused,
                useNetwork = useNetwork,
                fusedIntervalMs = fusedInterval,
                networkIntervalMs = networkInterval,
                networkMinDistanceM = networkMinDist
            )
        }

        fun hasFineLocationPermission(context: Context): Boolean {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }

        fun hasLocationPermission(context: Context): Boolean {
            return hasFineLocationPermission(context) ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }

        @SuppressLint("MissingPermission")
        fun getBestLastKnownLocation(context: Context): Location? {
            if (!hasLocationPermission(context)) return null
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val providers = listOfNotNull(
                if (hasFineLocationPermission(context)) LocationManager.GPS_PROVIDER else null,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) LocationManager.FUSED_PROVIDER else null,
                LocationManager.NETWORK_PROVIDER
            )
            var best: Location? = null
            for (p in providers) {
                val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
                if (best == null || loc.time > best.time) {
                    best = loc
                }
            }
            return best
        }

        private fun isRunning(context: Context): Boolean {
            val app = context.applicationContext as? VektorLogApp ?: return false
            return app.container.trackingRepository.isServiceRunning.value
        }

        private fun launchMainActivity(context: Context, shortcutAction: ShortcutAction? = null) {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                if (shortcutAction != null) {
                    putExtra(AppShortcutsManager.EXTRA_SHORTCUT_TARGET, shortcutAction.id)
                }
            }
            runCatching { context.startActivity(intent) }
        }

        /**
         * Starts foreground location tracking safely.
         * Returns true if the foreground service was launched; false if permission/Android 14+ FGS
         * restrictions prevented background start (falling back to opening MainActivity).
         */
        fun start(context: Context, trackName: String? = null, resumeExisting: Boolean = false): Boolean {
            if (!hasLocationPermission(context)) {
                launchMainActivity(context)
                return false
            }
            val intent = Intent(context, LocationTrackerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TRACK_NAME, trackName)
                putExtra(EXTRA_RESUME_EXISTING, resumeExisting)
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrElse {
                // Android 14-16 ForegroundServiceStartNotAllowedException / SecurityException from background
                launchMainActivity(context, ShortcutAction.START_TRACKING)
                false
            }
        }

        fun pause(context: Context) {
            if (!isRunning(context)) return
            val intent = Intent(context, LocationTrackerService::class.java).apply { action = ACTION_PAUSE }
            runCatching { context.startService(intent) }
        }

        fun resume(context: Context) {
            if (!isRunning(context)) {
                start(context, resumeExisting = true)
                return
            }
            val intent = Intent(context, LocationTrackerService::class.java).apply { action = ACTION_RESUME }
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            if (!isRunning(context)) {
                (context.applicationContext as? VektorLogApp)?.container?.trackingRepository
                    ?.setTrackingState(TrackingState.IDLE)
                return
            }
            val intent = Intent(context, LocationTrackerService::class.java).apply { action = ACTION_STOP }
            runCatching { context.startService(intent) }
        }

        fun refreshLocale(context: Context) {
            if (!isRunning(context)) return
            val intent = Intent(context, LocationTrackerService::class.java).apply { action = ACTION_REFRESH_LOCALE }
            runCatching { context.startService(intent) }
        }

        fun dropWaypoint(context: Context, category: WaypointCategory = WaypointCategory.POI, title: String? = null): Boolean {
            if (isRunning(context)) {
                val intent = Intent(context, LocationTrackerService::class.java).apply {
                    action = ACTION_DROP_WAYPOINT
                    putExtra(EXTRA_WAYPOINT_CATEGORY, category.name)
                    putExtra(EXTRA_WAYPOINT_TITLE, title)
                }
                return runCatching {
                    context.startService(intent)
                    true
                }.getOrDefault(false)
            }
            // Service not running: save directly using last known location without starting a zombie FGS
            val app = context.applicationContext as? VektorLogApp ?: return false
            val lastLoc = getBestLastKnownLocation(context) ?: return false
            val l10n = AppLocaleManager.wrapContext(context)
            val label = title?.takeIf { it.isNotBlank() } ?: when (category) {
                WaypointCategory.PARKING -> l10n.getString(R.string.waypoint_parked_car)
                else -> l10n.getString(R.string.waypoint_quick_pin)
            }
            app.container.applicationScope.launch(Dispatchers.IO) {
                app.container.trackingRepository.addWaypoint(
                    latitude = lastLoc.latitude,
                    longitude = lastLoc.longitude,
                    altitudeM = lastLoc.altitude,
                    title = label,
                    category = category,
                    trackId = null
                )
            }
            return true
        }
    }
}
