package com.vektorlog.gps

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.vektorlog.gps.data.model.AppThemeMode
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.service.LocationTrackerService
import com.vektorlog.gps.ui.navigation.VektorLogNavHost
import com.vektorlog.gps.ui.theme.VektorLogTheme
import com.vektorlog.gps.util.AppLocaleManager
import com.vektorlog.gps.util.AppShortcutsManager
import com.vektorlog.gps.util.ShortcutAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val pendingShortcutAction = MutableStateFlow<ShortcutAction?>(null)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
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

        setContent {
            val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(
                initialValue = VektorLogSettings(themeMode = initialThemeMode)
            )
            val shortcutAction by pendingShortcutAction.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDarkBars = when (settings.themeMode) {
                AppThemeMode.DARK, AppThemeMode.OLED_BLACK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> systemDark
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
                VektorLogNavHost(
                    container = container,
                    shortcutAction = shortcutAction,
                    onConsumeShortcutAction = { pendingShortcutAction.value = null }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val container = (application as VektorLogApp).container
        lifecycleScope.launch {
            val settings = container.settingsRepository.getCurrentSettings()
            val hasLoc = ContextCompat.checkSelfPermission(
                this@MainActivity,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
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
