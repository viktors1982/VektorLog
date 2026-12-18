package com.vektorlog.gps.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.vektorlog.gps.data.model.LiveLocationTelemetry
import com.vektorlog.gps.data.model.UnitSystem
import com.vektorlog.gps.util.FormatUtils

/**
 * Compact translucent OLED floating HUD pill (`42.5 km/h • 12.4 km • 14 sat`)
 * over navigation/camera apps. Supports draggable or click-through (`FLAG_NOT_TOUCHABLE`) modes.
 */
class FloatingTrackHudOverlay(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var hudView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isClickThrough = false

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun isShowing(): Boolean = hudView != null

    fun show(clickThrough: Boolean) {
        if (!canDrawOverlays()) return
        if (hudView != null) {
            setClickThrough(clickThrough)
            return
        }
        isClickThrough = clickThrough

        val tv = TextView(context).apply {
            setTextColor(Color.parseColor("#00E5FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(24, 12, 24, 12)
            text = "VektorLog • GPS..."
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC000000"))
                cornerRadius = 32f
                setStroke(2, Color.parseColor("#6600E5FF"))
            }
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val flags = baseFlags(clickThrough)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 140
        }

        attachDragListener(tv, params)

        runCatching {
            windowManager.addView(tv, params)
            hudView = tv
            layoutParams = params
        }
    }

    fun setClickThrough(clickThrough: Boolean) {
        isClickThrough = clickThrough
        val v = hudView ?: return
        val p = layoutParams ?: return
        p.flags = baseFlags(clickThrough)
        runCatching { windowManager.updateViewLayout(v, p) }
    }

    fun update(telemetry: LiveLocationTelemetry, satsUsed: Int, unitSystem: UnitSystem) {
        val v = hudView ?: return
        val speed = FormatUtils.formatSpeed(telemetry.speedMps, unitSystem)
        val dist = FormatUtils.formatDistance(telemetry.distanceMeters, unitSystem)
        val alt = FormatUtils.formatAltitude(telemetry.altitudeM, unitSystem)
        val text = "$speed • $dist • $alt • ${satsUsed}sat"
        v.post { v.text = text }
    }

    fun hide() {
        val v = hudView ?: return
        runCatching { windowManager.removeView(v) }
        hudView = null
        layoutParams = null
    }

    private fun baseFlags(clickThrough: Boolean): Int {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (clickThrough) {
            f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return f
    }

    private fun attachDragListener(view: View, params: WindowManager.LayoutParams) {
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        view.setOnTouchListener { _, event ->
            if (isClickThrough) return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    runCatching { windowManager.updateViewLayout(view, params) }
                    true
                }
                else -> false
            }
        }
    }
}
