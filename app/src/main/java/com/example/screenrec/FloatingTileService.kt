package com.example.screenrec

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Control center / Quick Settings tile: floating button on-off toggle */
class FloatingTileService : TileService() {

    private val prefs by lazy { getSharedPreferences("rec", Context.MODE_PRIVATE) }

    override fun onStartListening() {
        refresh()
    }

    override fun onClick() {
        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }
        if (prefs.getBoolean("floating", false)) {
            prefs.edit().putBoolean("floating", false).apply()
            try {
                startService(Intent(this, FloatingService::class.java).setAction(FloatingService.CLOSE))
            } catch (_: Exception) {}
        } else {
            prefs.edit().putBoolean("floating", true).apply()
            val i = Intent(this, FloatingService::class.java).setAction(FloatingService.SHOW)
            try { startForegroundService(i) } catch (_: Exception) {
                try { startService(i) } catch (_: Exception) {}
            }
        }
        refresh()
    }

    private fun refresh() {
        val t = qsTile ?: return
        val on = prefs.getBoolean("floating", false) && Settings.canDrawOverlays(this)
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "Floating Rec"
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        t.updateTile()
    }

    private fun openOverlaySettings() {
        val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE)
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(i)
        }
    }
}
