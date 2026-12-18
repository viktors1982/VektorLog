package com.vektorlog.gps.domain

import com.vektorlog.gps.data.local.SavedPlaceEntity
import com.vektorlog.gps.data.prefs.VektorLogSettings

enum class SecurityCheckId {
    PRIVACY_ZONES_CONFIGURED,
    EXPORT_REDACTION_ENABLED,
    APP_PIN_LOCK_ACTIVE,
    SCREEN_SHIELD_FLAG_SECURE,
    LOCAL_ONLY_OFFLINE_MAP,
    GNSS_SPOOFING_SENTINEL,
    ADVANCED_EXPORT_OBFUSCATION
}

data class SecurityCheckItem(
    val id: SecurityCheckId,
    val passed: Boolean,
    val weightPoints: Int
)

data class PrivacySecurityAuditSummary(
    val score: Int,
    val grade: String,
    val passedCount: Int,
    val totalCount: Int,
    val checks: List<SecurityCheckItem>
)

/**
 * Evaluates the user's real-time Security & Privacy Hardening Posture across 7 concrete controls
 * (0–100 score + letter grade A+..D) so users can harden their local location vault in seconds.
 */
object PrivacySecurityAuditEngine {

    fun audit(
        settings: VektorLogSettings,
        places: List<SavedPlaceEntity>
    ): PrivacySecurityAuditSummary {
        val hasPrivacyZones = places.any { it.isPrivacyZone }
        val hasPin = settings.appLockEnabled && settings.appLockPinHash.isNotBlank()
        val hasObfuscation = settings.exportEndpointTrimMeters > 0f ||
            settings.exportGeoIndistinguishabilityMeters > 0f ||
            settings.exportStripTimestamps

        val checks = listOf(
            SecurityCheckItem(SecurityCheckId.PRIVACY_ZONES_CONFIGURED, hasPrivacyZones, 18),
            SecurityCheckItem(SecurityCheckId.EXPORT_REDACTION_ENABLED, settings.privacyRedactionOnExport, 14),
            SecurityCheckItem(SecurityCheckId.APP_PIN_LOCK_ACTIVE, hasPin, 20),
            SecurityCheckItem(SecurityCheckId.SCREEN_SHIELD_FLAG_SECURE, settings.screenSecurityEnabled, 14),
            SecurityCheckItem(SecurityCheckId.LOCAL_ONLY_OFFLINE_MAP, !settings.onlineTilesAllowed, 12),
            SecurityCheckItem(SecurityCheckId.GNSS_SPOOFING_SENTINEL, settings.spoofingSentinelEnabled, 12),
            SecurityCheckItem(SecurityCheckId.ADVANCED_EXPORT_OBFUSCATION, hasObfuscation, 10)
        )

        val score = checks.filter { it.passed }.sumOf { it.weightPoints }.coerceIn(0, 100)
        val grade = when {
            score >= 92 -> "A+"
            score >= 80 -> "A"
            score >= 65 -> "B"
            score >= 45 -> "C"
            else -> "D"
        }
        return PrivacySecurityAuditSummary(
            score = score,
            grade = grade,
            passedCount = checks.count { it.passed },
            totalCount = checks.size,
            checks = checks
        )
    }
}
