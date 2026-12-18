package com.vektorlog.gps.util

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.vektorlog.gps.MainActivity
import com.vektorlog.gps.R

enum class ShortcutAction(val id: String) {
    START_TRACKING("start_tracking"),
    DROP_PARKING_PIN("drop_parking_pin"),
    OPEN_MAP("open_map"),
    OPEN_TIMELINE("open_timeline")
}

object AppShortcutsManager {

    const val EXTRA_SHORTCUT_TARGET = "com.vektorlog.gps.EXTRA_SHORTCUT_TARGET"

    fun refreshShortcuts(context: Context) {
        runCatching {
            val l10n = AppLocaleManager.wrapContext(context)
            val shortcuts = listOf(
                buildShortcut(
                    context,
                    ShortcutAction.START_TRACKING,
                    l10n.getString(R.string.shortcut_start_tracking),
                    R.drawable.ic_stat_vektorlog
                ),
                buildShortcut(
                    context,
                    ShortcutAction.DROP_PARKING_PIN,
                    l10n.getString(R.string.shortcut_park_car),
                    R.drawable.ic_stat_vektorlog
                ),
                buildShortcut(
                    context,
                    ShortcutAction.OPEN_MAP,
                    l10n.getString(R.string.shortcut_open_map),
                    R.drawable.ic_stat_vektorlog
                ),
                buildShortcut(
                    context,
                    ShortcutAction.OPEN_TIMELINE,
                    l10n.getString(R.string.shortcut_open_timeline),
                    R.drawable.ic_stat_vektorlog
                )
            )
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        }
    }

    private fun buildShortcut(
        context: Context,
        action: ShortcutAction,
        label: String,
        iconRes: Int
    ): ShortcutInfoCompat {
        val intent = Intent(context, MainActivity::class.java).apply {
            this.action = Intent.ACTION_VIEW
            putExtra(EXTRA_SHORTCUT_TARGET, action.id)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return ShortcutInfoCompat.Builder(context, action.id)
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(IconCompat.createWithResource(context, iconRes))
            .setIntent(intent)
            .build()
    }

    fun parseShortcutAction(intent: Intent?): ShortcutAction? {
        val id = intent?.getStringExtra(EXTRA_SHORTCUT_TARGET) ?: return null
        return ShortcutAction.entries.firstOrNull { it.id == id }
    }

    fun reportUsed(context: Context, action: ShortcutAction) {
        runCatching { ShortcutManagerCompat.reportShortcutUsed(context, action.id) }
    }
}
