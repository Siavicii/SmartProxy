package com.smart.proxy

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

class ProxyTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, ProxyService::class.java)
        if (ProxyService.isRunning) {
            stopService(intent)
        } else {
            ContextCompat.startForegroundService(this, intent)
        }
        updateTileState()
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        tile.state = if (ProxyService.isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Smart Proxy"
        tile.updateTile()
    }
}
