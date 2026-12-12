package com.beatwall.lyrics.spotify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import android.widget.Toast
import com.beatwall.lyrics.MediaSessionTracker
import com.beatwall.lyrics.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MoodDialWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (widgetId in appWidgetIds) {
            updateWidget(context, appWidgetManager, widgetId, null)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val appCtx = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())

        when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                refreshAllWidgets(appCtx)
            }
            ACTION_PLAYER_TOGGLE -> {
                val targetId = intent.getIntExtra(EXTRA_PLAYER_ID, MoodPlayerPref.SPOTIFY.id)
                val target = MoodPlayerPref.fromId(targetId)
                SpotifyPrefsStore.setPlayerPref(appCtx, target)
                refreshAllWidgets(appCtx)
                val label = if (target == MoodPlayerPref.YT_MUSIC) "YouTube Music" else "Spotify"
                mainHandler.post {
                    Toast.makeText(appCtx, "Player → $label", Toast.LENGTH_SHORT).show()
                }
            }
            ACTION_MOOD_TAP -> {
                val preset = MoodPreset.fromId(intent.getStringExtra(EXTRA_MOOD_ID))
                val pending = goAsync()
                // Immediately highlight the tapped button in Green (Spotify) or Red (YT Music)!
                SpotifyPrefsStore.setActiveMoodId(appCtx, preset.id)
                refreshAllWidgets(appCtx, statusOverride = "Rolling ${preset.shortLabel}...")

                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val res = SpotifyMoodEngine.triggerMood(appCtx, preset)
                        mainHandler.post {
                            Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show()
                        }
                        refreshAllWidgets(appCtx)
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_PLAY_PAUSE -> {
                val handled = MediaSessionTracker.getInstance(appCtx).togglePlayPause()
                if (!handled) {
                    // Nothing queued yet — smart resume triggers Auto-Pilot!
                    val pending = goAsync()
                    SpotifyPrefsStore.setActiveMoodId(appCtx, MoodPreset.AUTO_PILOT.id)
                    refreshAllWidgets(appCtx, statusOverride = "Starting Auto-Pilot...")
                    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                        try {
                            val res = SpotifyMoodEngine.triggerMood(appCtx, MoodPreset.AUTO_PILOT)
                            mainHandler.post {
                                Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show()
                            }
                            refreshAllWidgets(appCtx)
                        } finally {
                            pending.finish()
                        }
                    }
                } else {
                    mainHandler.postDelayed({ refreshAllWidgets(appCtx) }, 250L)
                }
            }
            ACTION_SKIP_NEXT -> {
                val tracker = MediaSessionTracker.getInstance(appCtx)
                val cur = tracker.getCurrentState()
                if (cur != null && cur.isPlaying && !cur.isNotebookLm && cur.artist.isNotBlank()) {
                    val pos = cur.currentPositionMs()
                    if (pos in 1_000L..12_000L) {
                        // Invisible Taste Learning: silently cool down quick-skipped artist for 30 days
                        SpotifyPrefsStore.recordQuickSkipArtist(appCtx, cur.artist)
                    }
                }
                tracker.skipToNext()
                mainHandler.postDelayed({ refreshAllWidgets(appCtx) }, 350L)
            }
        }
    }

    companion object {
        const val ACTION_MOOD_TAP = "com.beatwall.lyrics.ACTION_MOOD_DIAL_TAP"
        const val ACTION_PLAYER_TOGGLE = "com.beatwall.lyrics.ACTION_MOOD_PLAYER_TOGGLE"
        const val ACTION_PLAY_PAUSE = "com.beatwall.lyrics.ACTION_MOOD_PLAY_PAUSE"
        const val ACTION_SKIP_NEXT = "com.beatwall.lyrics.ACTION_MOOD_SKIP_NEXT"
        const val EXTRA_MOOD_ID = "mood_id"
        const val EXTRA_PLAYER_ID = "player_id"

        private val PILL_BUTTONS = listOf(
            Triple(R.id.btnWidgetEnergetic, MoodPreset.ENERGETIC, 101),
            Triple(R.id.btnWidgetDjEdm, MoodPreset.DJ_EDM, 102),
            Triple(R.id.btnWidgetUnplugged, MoodPreset.UNPLUGGED, 103),
            Triple(R.id.btnWidgetHindi, MoodPreset.HINDI, 104),
            Triple(R.id.btnWidgetOdiaEast, MoodPreset.ODIA_EAST, 105),
            Triple(R.id.btnWidgetEnglish, MoodPreset.ENGLISH, 106),
            Triple(R.id.btnWidgetSacred, MoodPreset.SACRED, 107),
            Triple(R.id.btnWidgetClassical, MoodPreset.CLASSICAL, 108),
            Triple(R.id.btnWidgetSoothing, MoodPreset.SOOTHING, 109)
        )

        fun refreshAllWidgets(context: Context, statusOverride: String? = null) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, MoodDialWidgetProvider::class.java))
            for (id in ids) updateWidget(context, mgr, id, statusOverride)
        }

        private fun isYtMusicActive(context: Context): Boolean {
            return when (SpotifyPrefsStore.getPlayerPref(context)) {
                MoodPlayerPref.YT_MUSIC -> true
                MoodPlayerPref.SPOTIFY -> false
                MoodPlayerPref.AUTO -> {
                    if (!SpotifyPrefsStore.isConnected(context)) true
                    else SpotifyPrefsStore.getLastPlayerPackage(context) == "com.google.android.apps.youtube.music"
                }
            }
        }

        private fun updateWidget(context: Context, mgr: AppWidgetManager, widgetId: Int, statusOverride: String?) {
            val views = RemoteViews(context.packageName, R.layout.widget_mood_dial)
            val ytActive = isYtMusicActive(context)
            val activeMoodId = SpotifyPrefsStore.getActiveMoodId(context)

            val basePlayerColor = if (ytActive) Color.parseColor("#FCA5A5") else Color.parseColor("#86EFAC")
            val liveAlbumAccent = SpotifyPrefsStore.getNowPlayingWidgetAccent(context)
            // Living Album-Color Widget Glow: softly tint active highlight with album art while keeping top player dots green/red
            val activeTextColor = if (liveAlbumAccent != 0) {
                ColorUtils.blendARGB(liveAlbumAccent, Color.WHITE, 0.44f)
            } else {
                basePlayerColor
            }
            val activePillBg = if (ytActive) R.drawable.widget_pill_active_yt_bg else R.drawable.widget_pill_active_spotify_bg
            val activeHeroBg = if (ytActive) R.drawable.widget_hero_yt_bg else R.drawable.widget_hero_spotify_bg

            // 1. Top Pure Player Selector (Green Spotify vs Red YT Music)
            if (ytActive) {
                views.setInt(R.id.btnWidgetToggleSpotify, "setBackgroundResource", R.drawable.widget_toggle_inactive_bg)
                views.setTextViewText(R.id.btnWidgetToggleSpotify, "Spotify")
                views.setTextColor(R.id.btnWidgetToggleSpotify, Color.parseColor("#D1D1D6"))

                views.setInt(R.id.btnWidgetToggleYtMusic, "setBackgroundResource", R.drawable.widget_toggle_yt_active_bg)
                views.setTextViewText(R.id.btnWidgetToggleYtMusic, "● YT Music")
                views.setTextColor(R.id.btnWidgetToggleYtMusic, Color.parseColor("#FCA5A5"))
            } else {
                views.setInt(R.id.btnWidgetToggleSpotify, "setBackgroundResource", R.drawable.widget_toggle_spotify_active_bg)
                views.setTextViewText(R.id.btnWidgetToggleSpotify, "● Spotify")
                views.setTextColor(R.id.btnWidgetToggleSpotify, Color.parseColor("#86EFAC"))

                views.setInt(R.id.btnWidgetToggleYtMusic, "setBackgroundResource", R.drawable.widget_toggle_inactive_bg)
                views.setTextViewText(R.id.btnWidgetToggleYtMusic, "YT Music")
                views.setTextColor(R.id.btnWidgetToggleYtMusic, Color.parseColor("#D1D1D6"))
            }

            // 2. Hero Auto-Pilot highlight when Auto-Pilot is the active mood
            val autoActive = activeMoodId == MoodPreset.AUTO_PILOT.id || activeMoodId.isBlank()
            views.setInt(
                R.id.btnWidgetAuto,
                "setBackgroundResource",
                if (autoActive) activeHeroBg else R.drawable.widget_hero_idle_bg
            )
            views.setTextColor(
                R.id.txtWidgetAutoTitle,
                if (autoActive) activeTextColor else Color.WHITE
            )
            val liveSub = statusOverride ?: run {
                val nowTitle = SpotifyPrefsStore.getNowPlayingWidgetTitle(context)
                if (!nowTitle.isNullOrBlank()) {
                    val shortTitle = if (nowTitle.length > 26) nowTitle.take(25).trimEnd() + "…" else nowTitle
                    "▶ $shortTitle · ${MoodDialMatrix.detectLiveWindow(context).label}"
                } else {
                    MoodDialMatrix.getLiveWidgetSubtitle(context)
                }
            }
            views.setTextViewText(R.id.txtWidgetAutoSub, liveSub)

            // 3. 9 Playable Mood Pills — highlight whichever one is tapped/active in Green or Red
            for ((viewId, preset, reqCode) in PILL_BUTTONS) {
                val isSelected = activeMoodId == preset.id
                views.setInt(
                    viewId,
                    "setBackgroundResource",
                    if (isSelected) activePillBg else R.drawable.widget_glass_pill_bg
                )
                views.setTextColor(
                    viewId,
                    if (isSelected) activeTextColor else Color.WHITE
                )
                bindTap(context, views, viewId, preset, reqCode, ytActive)
            }

            bindPlayerToggle(context, views, R.id.btnWidgetToggleSpotify, MoodPlayerPref.SPOTIFY, 201)
            bindPlayerToggle(context, views, R.id.btnWidgetToggleYtMusic, MoodPlayerPref.YT_MUSIC, 202)
            bindTap(context, views, R.id.btnWidgetAuto, MoodPreset.AUTO_PILOT, 100, ytActive)

            // 4. Compact Play/Pause (live ⏸ / ▶) + Next (⏭) glass buttons beside Auto-Pilot
            val isCurrentlyPlaying = !SpotifyPrefsStore.getNowPlayingWidgetTitle(context).isNullOrBlank()
            views.setTextViewText(R.id.btnWidgetPlayPause, if (isCurrentlyPlaying) "⏸" else "▶")
            views.setTextColor(R.id.btnWidgetPlayPause, if (isCurrentlyPlaying) activeTextColor else Color.WHITE)
            views.setInt(
                R.id.btnWidgetPlayPause,
                "setBackgroundResource",
                if (isCurrentlyPlaying) activePillBg else R.drawable.widget_glass_pill_bg
            )
            bindSimpleAction(context, views, R.id.btnWidgetPlayPause, ACTION_PLAY_PAUSE, 203)
            bindSimpleAction(context, views, R.id.btnWidgetNext, ACTION_SKIP_NEXT, 204)

            mgr.updateAppWidget(widgetId, views)
        }

        private fun bindSimpleAction(context: Context, views: RemoteViews, viewId: Int, actionStr: String, reqCode: Int) {
            val intent = Intent(context, MoodDialWidgetProvider::class.java).apply {
                action = actionStr
            }
            val pi = PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(viewId, pi)
        }

        private fun bindPlayerToggle(context: Context, views: RemoteViews, viewId: Int, pref: MoodPlayerPref, reqCode: Int) {
            val intent = Intent(context, MoodDialWidgetProvider::class.java).apply {
                action = ACTION_PLAYER_TOGGLE
                putExtra(EXTRA_PLAYER_ID, pref.id)
            }
            val pi = PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(viewId, pi)
        }

        private fun bindTap(
            context: Context,
            views: RemoteViews,
            viewId: Int,
            preset: MoodPreset,
            reqCode: Int,
            useActivityTrampoline: Boolean
        ) {
            // Spotify uses pure background Broadcast (ZERO window, ZERO One UI black slide-up flash!).
            // YouTube Music uses the zero-preview trampoline Activity so cold YT Music launches bypass BAL.
            val pi = if (useActivityTrampoline) {
                val intent = Intent(context, MoodLaunchActivity::class.java).apply {
                    putExtra(EXTRA_MOOD_ID, preset.id)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                PendingIntent.getActivity(
                    context,
                    reqCode,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                val intent = Intent(context, MoodDialWidgetProvider::class.java).apply {
                    action = ACTION_MOOD_TAP
                    putExtra(EXTRA_MOOD_ID, preset.id)
                }
                PendingIntent.getBroadcast(
                    context,
                    reqCode,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            views.setOnClickPendingIntent(viewId, pi)
        }
    }
}
