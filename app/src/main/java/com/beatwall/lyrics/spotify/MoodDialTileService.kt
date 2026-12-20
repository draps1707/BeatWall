package com.beatwall.lyrics.spotify

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * BeatWall v22.6 — Quick Settings Pull-Down Auto-Pilot Tile
 * One tap from any app rolls the 9-Axis Circadian + Weather discovery engine
 * via the transparent MoodLaunchActivity trampoline so Android 14/15 grants
 * full foreground launch permission for YouTube Music & cold Spotify wake-ups.
 */
class MoodDialTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        DriveDiagnosticsLog.record(applicationContext, "WIDGET_TAP", "src=qs_tile preset=BeatFlow", channel = DiagChannel.BRAIN)
        val launchIntent = Intent(this, MoodLaunchActivity::class.java).apply {
            putExtra(MoodDialWidgetProvider.EXTRA_MOOD_ID, MoodPreset.AUTO_PILOT.id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                301,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(launchIntent)
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val pref = SpotifyPrefsStore.getPlayerPref(applicationContext)
        val ready = pref == MoodPlayerPref.YT_MUSIC ||
            SpotifyPrefsStore.isConnected(applicationContext) ||
            pref == MoodPlayerPref.AUTO
        tile.label = "MoodDial"
        tile.subtitle = MoodDialMatrix.detectLiveWindow(applicationContext).label
        tile.state = if (ready) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}
