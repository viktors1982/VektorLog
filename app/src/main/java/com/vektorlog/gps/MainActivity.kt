package com.vektorlog.gps

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.vektorlog.gps.data.model.AppThemeMode
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.domain.AppSecurityLockEngine
import com.vektorlog.gps.service.LocationTrackerService
import com.vektorlog.gps.ui.components.AppLockGateOverlay
import com.vektorlog.gps.ui.navigation.VektorLogNavHost
import com.vektorlog.gps.ui.theme.VektorLogTheme
import com.vektorlog.gps.util.AppLocaleManager
import com.vektorlog.gps.util.AppShortcutsManager
import com.vektorlog.gps.util.ShortcutAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private companion object {
        const val KEY_VAULT_LOCKED = "vektorlog_vault_locked"
        const val KEY_PROCESS_TOKEN = "vektorlog_process_token"
        const val KEY_BACKGROUNDED_ELAPSED_MS = "vektorlog_backgrounded_elapsed_ms"
    }

    private val pendingShortcutAction = MutableStateFlow<ShortcutAction?>(null)
    private val isVaultLocked = MutableStateFlow(false)
    private var backgroundedElapsedMs: Long = 0L

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val container = (application as VektorLogApp).container
        outState.putBoolean(KEY_VAULT_LOCKED, isVaultLocked.value)
        outState.putString(KEY_PROCESS_TOKEN, container.processSessionToken)
        outState.putLong(KEY_BACKGROUNDED_ELAPSED_MS, backgroundedElapsedMs)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AppShortcutsManager.parseShortcutAction(intent)?.let {
            intent.removeExtra(AppShortcutsManager.EXTRA_SHORTCUT_TARGET)
            AppShortcutsManager.reportUsed(this, it)
            pendingShortcutAction.value = it
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        if (savedInstanceState == null) {
            AppShortcutsManager.parseShortcutAction(intent)?.let {
                intent.removeExtra(AppShortcutsManager.EXTRA_SHORTCUT_TARGET)
                AppShortcutsManager.reportUsed(this, it)
                pendingShortcutAction.value = it
            }
        }
        AppShortcutsManager.refreshShortcuts(this)

        val container = (application as VektorLogApp).container
        lifecycleScope.launch {
            runCatching { container.settingsRepository.recordFirstLaunchIfNeeded() }
        }

        val initialThemeMode = container.settingsRepository.getCachedThemeMode()
        val initialScreenSecure = container.settingsRepository.getCachedScreenSecurityEnabled()
        val initialAppLockEnabled = container.settingsRepository.getCachedAppLockEnabled()
        val initialPinHash = container.settingsRepository.getCachedAppLockPinHash()
        val initialFailedAttempts = container.settingsRepository.getCachedAppLockFailedAttempts()
        val initialLockedUntilMs = container.settingsRepository.getCachedAppLockLockedUntilMs()

        isVaultLocked.value = AppSecurityLockEngine.resolveInitialLockState(
            appLockEnabled = initialAppLockEnabled,
            hasSavedInstanceState = savedInstanceState != null,
            savedLockState = if (savedInstanceState?.containsKey(KEY_VAULT_LOCKED) == true) {
                savedInstanceState.getBoolean(KEY_VAULT_LOCKED, true)
            } else {
                null
            },
            savedProcessToken = savedInstanceState?.getString(KEY_PROCESS_TOKEN),
            currentProcessToken = container.processSessionToken
        )
        backgroundedElapsedMs = savedInstanceState?.getLong(KEY_BACKGROUNDED_ELAPSED_MS, 0L) ?: 0L

        if (initialScreenSecure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        setContent {
            val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(
                initialValue = VektorLogSettings(
                    themeMode = initialThemeMode,
                    screenSecurityEnabled = initialScreenSecure,
                    appLockEnabled = initialAppLockEnabled,
                    appLockPinHash = initialPinHash,
                    appLockFailedAttempts = initialFailedAttempts,
                    appLockLockedUntilMs = initialLockedUntilMs
                )
            )
            val shortcutAction by pendingShortcutAction.collectAsStateWithLifecycle()
            val vaultLocked by isVaultLocked.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDarkBars = when (settings.themeMode) {
                AppThemeMode.DARK, AppThemeMode.OLED_BLACK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> systemDark
            }

            DisposableEffect(settings.screenSecurityEnabled) {
                if (settings.screenSecurityEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                onDispose {}
            }

            DisposableEffect(useDarkBars) {
                val style = if (useDarkBars) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }

            VektorLogTheme(themeMode = settings.themeMode) {
                if (vaultLocked && settings.appLockEnabled && settings.appLockPinHash.isNotBlank()) {
                    AppLockGateOverlay(
                        storedPinHash = settings.appLockPinHash,
                        persistedFailedAttempts = settings.appLockFailedAttempts,
                        persistedLockedUntilMs = settings.appLockLockedUntilMs,
                        onAttemptStateChanged = { fails, lockUntil ->
                            lifecycleScope.launch {
                                container.settingsRepository.updateAppLockAttemptState(fails, lockUntil)
                            }
                        },
                        onUnlocked = {
                            isVaultLocked.value = false
                            backgroundedElapsedMs = 0L
                        }
                    )
                } else {
                    VektorLogNavHost(
                        container = container,
                        shortcutAction = shortcutAction,
                        onConsumeShortcutAction = { pendingShortcutAction.value = null },
                        onRequestImmediateLock = {
                            if (settings.appLockEnabled && settings.appLockPinHash.isNotBlank()) {
                                isVaultLocked.value = true
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            backgroundedElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    override fun onStart() {
        super.onStart()
        val container = (application as VektorLogApp).container
        lifecycleScope.launch {
            val settings = container.settingsRepository.getCurrentSettings()
            if (backgroundedElapsedMs > 0L) {
                if (AppSecurityLockEngine.shouldRelockAfterBackground(
                        appLockEnabled = settings.appLockEnabled,
                        hasConfiguredPin = settings.appLockPinHash.isNotBlank(),
                        backgroundedAtMs = backgroundedElapsedMs,
                        resumedAtMs = SystemClock.elapsedRealtime(),
                        timeoutSeconds = settings.appLockTimeoutSec
                    )
                ) {
                    isVaultLocked.value = true
                }
                backgroundedElapsedMs = 0L
            }
            val hasLoc = LocationTrackerService.hasLocationPermission(this@MainActivity)
            if (settings.autoResumeAfterBoot &&
                settings.trackingWasInterrupted &&
                hasLoc &&
                !container.trackingRepository.isServiceRunning.value
            ) {
                LocationTrackerService.start(this@MainActivity, resumeExisting = true)
            }
        }
    }
}
