package com.vektorlog.gps.ui.onboarding

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vektorlog.gps.R
import com.vektorlog.gps.VektorLogContainer
import com.vektorlog.gps.data.model.AppThemeMode
import com.vektorlog.gps.data.model.TrackingProfile
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.data.prefs.VektorLogSettings
import com.vektorlog.gps.ui.labelRes
import com.vektorlog.gps.ui.theme.VektorColors
import kotlinx.coroutines.launch

@Composable
fun OnboardingScreen(
    container: VektorLogContainer,
    onCompleted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settingsFlow.collectAsStateWithLifecycle(VektorLogSettings())
    var step by remember { mutableIntStateOf(0) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Spacer(Modifier.height(24.dp))
            Text(
                text = "VEKTORLOG • ${step + 1}/3",
                color = VektorColors.Cyan,
                fontWeight = FontWeight.Bold
            )

            when (step) {
                0 -> {
                    Text(
                        text = stringResource(R.string.onboarding_step1_title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.onboarding_step1_body),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(R.string.onboarding_bullet_1), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.onboarding_bullet_2), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.onboarding_bullet_3), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.onboarding_bullet_4), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(R.string.onboarding_bullet_5), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                1 -> {
                    Text(
                        text = stringResource(R.string.onboarding_step2_title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.onboarding_step2_body),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            val perms = buildList {
                                add(Manifest.permission.ACCESS_FINE_LOCATION)
                                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    add(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }.toTypedArray()
                            permLauncher.launch(perms)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.live_grant_permission))
                    }
                    OutlinedButton(
                        onClick = {
                            val batterySettings = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = "package:${context.packageName}".toUri()
                            }
                            runCatching { context.startActivity(batterySettings) }
                                .onFailure { runCatching { context.startActivity(appDetails) } }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_battery_unrestricted))
                    }
                }
                else -> {
                    Text(
                        text = stringResource(R.string.onboarding_step3_title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.onboarding_step3_body),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Text(stringResource(R.string.onboarding_default_profile), fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            TrackingProfile.ULTRA_PRECISION to stringResource(R.string.profile_ultra),
                            TrackingProfile.BALANCED_SMART to stringResource(R.string.profile_smart),
                            TrackingProfile.TIMELINE_PASSIVE to stringResource(R.string.profile_timeline_short)
                        ).forEach { (p, lbl) ->
                            FilterChip(
                                selected = settings.trackingProfile == p,
                                onClick = { scope.launch { container.settingsRepository.setTrackingProfile(p) } },
                                label = { Text(lbl) }
                            )
                        }
                    }

                    Text(stringResource(R.string.settings_units_label), fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        UnitSystem.entries.forEach { u ->
                            FilterChip(
                                selected = settings.unitSystem == u,
                                onClick = { scope.launch { container.settingsRepository.setUnitSystem(u) } },
                                label = { Text(stringResource(u.labelRes())) }
                            )
                        }
                    }

                    Text(stringResource(R.string.settings_theme_label), fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            AppThemeMode.OLED_BLACK,
                            AppThemeMode.DARK,
                            AppThemeMode.LIGHT
                        ).forEach { t ->
                            FilterChip(
                                selected = settings.themeMode == t,
                                onClick = { scope.launch { container.settingsRepository.setThemeMode(t) } },
                                label = { Text(stringResource(t.labelRes())) }
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (step > 0) {
                OutlinedButton(
                    onClick = { step-- },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.action_back))
                }
            }
            Button(
                onClick = {
                    if (step < 2) {
                        step++
                    } else {
                        scope.launch {
                            container.settingsRepository.setOnboardingCompleted(true)
                            onCompleted()
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    if (step < 2) stringResource(R.string.onboarding_next)
                    else stringResource(R.string.onboarding_finish)
                )
            }
        }
    }
}
