package com.geminiwings.app.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.geminiwings.app.agent.AgentRuntime
import com.geminiwings.app.service.WingsAccessibilityService

class WingsTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val service = WingsAccessibilityService.instance
        if (service == null) {
            Toast.makeText(
                this,
                "Enable GeminiWings in Accessibility settings first.",
                Toast.LENGTH_SHORT
            ).show()
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            return
        }

        val nowVisible = service.toggleOverlay()
        syncTileState(nowVisible)
    }

    private fun syncTileState(visible: Boolean = AgentRuntime.overlayVisible.value) {
        val tile = qsTile ?: return
        val connected = WingsAccessibilityService.instance != null
        tile.state = when {
            !connected -> Tile.STATE_INACTIVE
            visible -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
