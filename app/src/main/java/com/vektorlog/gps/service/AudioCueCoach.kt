package com.vektorlog.gps.service

import android.content.Context
import android.content.res.Configuration
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import com.vektorlog.gps.R
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.util.AppLocaleManager
import com.vektorlog.gps.util.FormatUtils
import java.util.Locale

/**
 * Hands-free Android Text-to-Speech (TTS) audio coach for distance splits and off-route alerts.
 * Respects the active EN/LV locale selected in VektorLog Settings, falls back cleanly to English
 * strings if the device lacks Latvian TTS voice data, queues an early announcement while binding,
 * and gracefully no-ops if a device has no TTS engine installed.
 */
class AudioCueCoach(private val context: Context) {

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var isReady: Boolean = false
    @Volatile
    private var useEnglishFallback: Boolean = false
    @Volatile
    private var pendingBuilder: ((Context) -> String)? = null

    @Synchronized
    fun ensureInitialized() {
        if (tts != null) return
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    isReady = true
                    tts?.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    applyCurrentLocale()
                    val queued = pendingBuilder
                    pendingBuilder = null
                    if (queued != null) {
                        speak(queued(speechContext()))
                    }
                }
            }
        }
    }

    @Synchronized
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
            useEnglishFallback = true
        } else {
            useEnglishFallback = false
        }
    }

    fun announceSplit(
        distanceMeters: Double,
        splitSpeedMps: Float,
        elevationGainM: Double,
        unitSystem: UnitSystem
    ) {
        val builder: (Context) -> String = { l10n ->
            val distText = FormatUtils.formatDistance(distanceMeters, unitSystem)
            val paceText = if (splitSpeedMps.isFinite() && splitSpeedMps >= 0.25f) {
                FormatUtils.formatPace(splitSpeedMps, unitSystem)
            } else {
                FormatUtils.formatSpeed(splitSpeedMps, unitSystem)
            }
            val elevText = FormatUtils.formatAltitude(elevationGainM, unitSystem)
            l10n.getString(R.string.tts_split_announcement, distText, paceText, elevText)
        }
        speakOrQueue(builder)
    }

    fun announceOffRoute(offRouteMeters: Double, unitSystem: UnitSystem) {
        val builder: (Context) -> String = { l10n ->
            val distText = FormatUtils.formatDistance(offRouteMeters, unitSystem)
            l10n.getString(R.string.tts_off_route_warning, distText)
        }
        speakOrQueue(builder)
    }

    private fun speakOrQueue(builder: (Context) -> String) {
        if (!isReady) {
            pendingBuilder = builder
            ensureInitialized()
            return
        }
        applyCurrentLocale()
        speak(builder(speechContext()))
    }

    private fun speechContext(): Context {
        if (!useEnglishFallback) return AppLocaleManager.wrapContext(context)
        val cfg = Configuration(context.resources.configuration)
        cfg.setLocale(Locale.US)
        return context.createConfigurationContext(cfg)
    }

    private fun speak(text: String) {
        val engine = tts ?: return
        if (!isReady || text.isBlank()) return
        runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vektor_cue_${System.currentTimeMillis()}")
        }
    }

    @Synchronized
    fun shutdown() {
        isReady = false
        pendingBuilder = null
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}
