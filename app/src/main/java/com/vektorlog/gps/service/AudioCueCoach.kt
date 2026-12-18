package com.vektorlog.gps.service

import android.content.Context
import android.speech.tts.TextToSpeech
import com.vektorlog.gps.R
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.util.AppLocaleManager
import com.vektorlog.gps.util.FormatUtils
import java.util.Locale

/**
 * Hands-free Android Text-to-Speech (TTS) audio coach for distance splits and off-route alerts.
 * Respects the active EN/LV locale selected in VektorLog Settings and gracefully no-ops if
 * a device has no TTS engine installed.
 */
class AudioCueCoach(private val context: Context) {

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var isReady: Boolean = false

    fun ensureInitialized() {
        if (tts != null) return
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    isReady = true
                    applyCurrentLocale()
                }
            }
        }
    }

    fun applyCurrentLocale() {
        val engine = tts ?: return
        if (!isReady) return
        val wrapped = AppLocaleManager.wrapContext(context)
        val locale = wrapped.resources.configuration.locales.let {
            if (!it.isEmpty) it[0] else Locale.US
        }
        val res = runCatching { engine.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            runCatching { engine.setLanguage(Locale.US) }
        }
    }

    fun announceSplit(
        distanceMeters: Double,
        splitSpeedMps: Float,
        elevationGainM: Double,
        unitSystem: UnitSystem
    ) {
        if (!isReady) {
            ensureInitialized()
            return
        }
        val l10n = AppLocaleManager.wrapContext(context)
        val distText = FormatUtils.formatDistance(distanceMeters, unitSystem)
        val paceText = FormatUtils.formatPace(splitSpeedMps, unitSystem)
        val elevText = FormatUtils.formatAltitude(elevationGainM, unitSystem)
        val spoken = l10n.getString(R.string.tts_split_announcement, distText, paceText, elevText)
        speak(spoken)
    }

    fun announceOffRoute(offRouteMeters: Double, unitSystem: UnitSystem) {
        if (!isReady) {
            ensureInitialized()
            return
        }
        val l10n = AppLocaleManager.wrapContext(context)
        val distText = FormatUtils.formatDistance(offRouteMeters, unitSystem)
        speak(l10n.getString(R.string.tts_off_route_warning, distText))
    }

    private fun speak(text: String) {
        val engine = tts ?: return
        if (!isReady || text.isBlank()) return
        applyCurrentLocale()
        runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vektor_cue_${System.currentTimeMillis()}")
        }
    }

    fun shutdown() {
        isReady = false
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}
