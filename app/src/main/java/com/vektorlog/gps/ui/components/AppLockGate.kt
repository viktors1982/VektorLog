package com.vektorlog.gps.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vektorlog.gps.R
import com.vektorlog.gps.domain.AppSecurityLockEngine
import com.vektorlog.gps.ui.theme.VektorColors
import kotlinx.coroutines.delay

/**
 * Full-screen OLED PIN Vault Lock overlay protecting local location history, maps, and exports.
 * Uses constant-time PBKDF2-SHA256 verification and exponential brute-force lockout cooldowns.
 */
@Composable
fun AppLockGateOverlay(
    storedPinHash: String,
    onUnlocked: () -> Unit,
    modifier: Modifier = Modifier
) {
    var enteredPin by remember { mutableStateOf("") }
    var failedAttempts by remember { mutableIntStateOf(0) }
    var lockedUntilMs by remember { mutableLongStateOf(0L) }
    var cooldownRemainingSec by remember { mutableIntStateOf(0) }
    var errorMessage by remember { mutableStateOf(false) }

    LaunchedEffect(lockedUntilMs) {
        while (lockedUntilMs > System.currentTimeMillis()) {
            cooldownRemainingSec = ((lockedUntilMs - System.currentTimeMillis() + 999L) / 1000L).toInt().coerceAtLeast(1)
            delay(500L)
        }
        cooldownRemainingSec = 0
    }

    fun submitAttempt() {
        if (enteredPin.length < 4 || cooldownRemainingSec > 0) return
        val outcome = AppSecurityLockEngine.evaluatePinAttempt(
            candidatePin = enteredPin,
            storedRecord = storedPinHash,
            priorFailedAttempts = failedAttempts,
            lockedUntilEpochMs = lockedUntilMs,
            nowMs = System.currentTimeMillis()
        )
        if (outcome.unlocked) {
            enteredPin = ""
            errorMessage = false
            onUnlocked()
        } else {
            failedAttempts = outcome.failedAttempts
            lockedUntilMs = outcome.lockedUntilEpochMs
            cooldownRemainingSec = outcome.remainingCooldownSec
            enteredPin = ""
            errorMessage = true
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            border = BorderStroke(1.dp, VektorColors.Cyan.copy(alpha = 0.55f)),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = VektorColors.Cyan,
                    modifier = Modifier.size(44.dp)
                )
                Text(
                    text = stringResource(R.string.lock_screen_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.lock_screen_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                // Masked PIN dot indicators
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 6.dp)
                ) {
                    val dotCount = maxOf(4, enteredPin.length)
                    for (i in 0 until dotCount) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(
                                    if (i < enteredPin.length) VektorColors.Cyan else MaterialTheme.colorScheme.outline
                                )
                        )
                    }
                }

                if (cooldownRemainingSec > 0) {
                    Text(
                        text = stringResource(R.string.lock_screen_cooldown_fmt, cooldownRemainingSec),
                        color = VektorColors.Coral,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                } else if (errorMessage) {
                    Text(
                        text = stringResource(R.string.lock_screen_wrong_pin),
                        color = VektorColors.Coral,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }

                // Numeric keypad
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9")
                )
                rows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        row.forEach { digit ->
                            OutlinedButton(
                                onClick = {
                                    if (enteredPin.length < 8 && cooldownRemainingSec == 0) {
                                        enteredPin += digit
                                        errorMessage = false
                                    }
                                },
                                enabled = cooldownRemainingSec == 0,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(52.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text(digit, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            if (enteredPin.isNotEmpty()) enteredPin = enteredPin.dropLast(1)
                        },
                        enabled = enteredPin.isNotEmpty() && cooldownRemainingSec == 0,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = stringResource(R.string.action_delete))
                    }
                    OutlinedButton(
                        onClick = {
                            if (enteredPin.length < 8 && cooldownRemainingSec == 0) {
                                enteredPin += "0"
                                errorMessage = false
                            }
                        },
                        enabled = cooldownRemainingSec == 0,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("0", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = { submitAttempt() },
                        enabled = enteredPin.length >= 4 && cooldownRemainingSec == 0,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(stringResource(R.string.lock_screen_unlock_btn), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}
