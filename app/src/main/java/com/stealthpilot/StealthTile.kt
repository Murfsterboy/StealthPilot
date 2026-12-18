package com.stealthpilot

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile (works from the lock screen, for emergencies):
 *   Stealth on        -> tap for Back online
 *   Back online       -> tap to resume Stealth
 *   Off               -> tap to start Stealth by hand (tap again to end it)
 */
class StealthTile : TileService() {
    override fun onStartListening() {
        update()
    }

    override fun onClick() {
        val s = Store.get(this)
        val action = when {
            s.stealthOn && s.manual && s.inside.isEmpty() -> StealthService.A_MANUAL_OFF
            s.stealthOn -> StealthService.A_OVERRIDE
            s.overridden() -> StealthService.A_RESUME
            s.manual -> StealthService.A_MANUAL_OFF
            else -> StealthService.A_MANUAL_ON
        }
        if (!StealthService.send(this, action, "tile")) {
            // Android didn't let the tile start the service: open the app to do it instead.
            val intent = Intent(this, MainActivity::class.java)
                .setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                )
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }
    }

    private fun update() {
        val tile = qsTile ?: return
        val s = Store.get(this)
        tile.state = if (s.stealthOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        tile.subtitle = when {
            s.stealthOn -> "On · tap for Back online"
            s.overridden() -> "Back online"
            else -> "Off"
        }
        tile.updateTile()
    }

    companion object {
        fun refresh(ctx: Context) {
            try {
                requestListeningState(ctx, ComponentName(ctx, StealthTile::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
