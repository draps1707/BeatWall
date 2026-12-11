package com.beatwall.lyrics.spotify

import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * BeatWall v21.6 — Quick Settings Pull-Down Auto-Pilot Tile
 * One tap from any app rolls the 9-Axis Circadian + Weather discovery engine straight into Spotify.
 */
class MoodDialTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val appCtx = applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            Toast.makeText(appCtx, "Rolling 9-Axis Auto-Pilot...", Toast.LENGTH_SHORT).show()
        }
        scope.launch {
            val res = SpotifyMoodEngine.triggerMood(appCtx, MoodPreset.AUTO_PILOT)
            mainHandler.post {
                Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show()
                refreshTile()
            }
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        tile.label = "MoodDial"
        tile.subtitle = MoodDialMatrix.detectLiveWindow(applicationContext).label
        tile.state = if (SpotifyPrefsStore.isConnected(applicationContext)) {
            Tile.STATE_ACTIVE
        } else {
            Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
