package com.beatwall.lyrics.spotify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class MoodDialWidgetProvider : AppWidgetProvider() {

    private fun guardPendingResult(pending: PendingResult, mainHandler: Handler): () -> Unit {
        val finished = AtomicBoolean(false)
        val finishOnce = {
            if (finished.compareAndSet(false, true)) {
                try { pending.finish() } catch (_: Throwable) {}
            }
        }
        mainHandler.postDelayed({ finishOnce() }, 8_500L)
        return finishOnce
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        SleepFadeController.ensureResumedIfActive(context)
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
                SleepFadeController.ensureResumedIfActive(appCtx)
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
                DriveDiagnosticsLog.record(appCtx, "WIDGET_TAP", "src=widget preset=${preset.shortLabel}", channel = DiagChannel.BRAIN)
                val finishPending = guardPendingResult(goAsync(), mainHandler)
                SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(appCtx)
                SpotifyPrefsStore.setActiveMoodId(appCtx, preset.id)
                refreshAllWidgets(appCtx, statusOverride = "Rolling ${preset.shortLabel}...")

                activeMoodTapJob?.cancel()
                activeMoodTapJob = SpotifyMoodEngine.appIoScope.launch {
                    try {
                        val res = SpotifyMoodEngine.triggerMood(appCtx, preset)
                        if (res.message != "Switched to newer mood") {
                            mainHandler.post {
                                Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show()
                            }
                            refreshAllWidgets(appCtx)
                        }
                    } catch (_: kotlinx.coroutines.CancellationException) {
                        // Superseded by a newer mood tap — exit silently
                    } catch (_: Throwable) {
                        mainHandler.post {
                            Toast.makeText(appCtx, "Couldn't roll ${preset.shortLabel} — tap again", Toast.LENGTH_SHORT).show()
                        }
                        refreshAllWidgets(appCtx)
                    } finally {
                        finishPending()
                    }
                }
            }
            ACTION_LOVE_TRACK -> {
                val finishPending = guardPendingResult(goAsync(), mainHandler)
                SpotifyMoodEngine.appIoScope.launch {
                    try {
                        val res = SpotifyMoodEngine.loveCurrentTrack(appCtx)
                        mainHandler.post {
                            Toast.makeText(appCtx, res.message, Toast.LENGTH_SHORT).show()
                        }
                        refreshAllWidgets(appCtx)
                    } catch (_: Throwable) {
                        refreshAllWidgets(appCtx)
                    } finally {
                        finishPending()
                    }
                }
            }
            ACTION_MORE_LIKE_THIS -> {
                val finishPending = guardPendingResult(goAsync(), mainHandler)
                SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(appCtx)
                refreshAllWidgets(appCtx, statusOverride = "Seeding Radio ∞...")
                SpotifyMoodEngine.appIoScope.launch {
                    try {
                        val res = SpotifyMoodEngine.triggerMoreLikeThis(appCtx)
                        mainHandler.post {
                            Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show()
                        }
                        refreshAllWidgets(appCtx)
                    } catch (_: Throwable) {
                        mainHandler.post {
                            Toast.makeText(appCtx, "Couldn't seed Radio ∞ — tap again", Toast.LENGTH_SHORT).show()
                        }
                        refreshAllWidgets(appCtx)
                    } finally {
                        finishPending()
                    }
                }
            }
            ACTION_SLEEP_FADE -> {
                SleepFadeController.toggle30Min(appCtx)
            }
            ACTION_PLAY_PAUSE -> {
                val tracker = MediaSessionTracker.getInstance(appCtx)
                val wasPlaying = tracker.getCurrentState()?.isPlaying == true
                if (wasPlaying) {
                    BeatWallAutoMediaService.notifyExternalUserPause()
                }
                val handled = tracker.togglePlayPause()
                if (!handled) {
                    val finishPending = guardPendingResult(goAsync(), mainHandler)
                    SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(appCtx)
                    refreshAllWidgets(appCtx, statusOverride = "Resuming playback...")
                    SpotifyMoodEngine.appIoScope.launch {
                        try {
                            // Try resuming paused Spotify playback first before ever rolling Auto-Pilot
                            val resumed = SpotifyMoodEngine.resumePausedSpotifyPlayback(appCtx)
                            if (resumed) {
                                delay(350L)
                                refreshAllWidgets(appCtx)
                            } else {
                                SpotifyPrefsStore.setActiveMoodId(appCtx, MoodPreset.AUTO_PILOT.id)
                                refreshAllWidgets(appCtx, statusOverride = "Starting BeatFlow...")
                                val res = SpotifyMoodEngine.triggerMood(appCtx, MoodPreset.AUTO_PILOT)
                                mainHandler.post {
                                    Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show()
                                }
                                refreshAllWidgets(appCtx)
                            }
                        } catch (_: Throwable) {
                            mainHandler.post {
                                Toast.makeText(appCtx, "Couldn't start playback — tap again", Toast.LENGTH_SHORT).show()
                            }
                            refreshAllWidgets(appCtx)
                        } finally {
                            finishPending()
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
                        SpotifyPrefsStore.recordQuickSkipArtist(appCtx, cur.artist)
                    }
                }
                tracker.skipToNext()
                mainHandler.postDelayed({ refreshAllWidgets(appCtx) }, 350L)
            }
        }
    }

    companion object {
        @Volatile private var activeMoodTapJob: kotlinx.coroutines.Job? = null
        const val ACTION_MOOD_TAP = "com.beatwall.lyrics.ACTION_MOOD_DIAL_TAP"
        const val ACTION_PLAYER_TOGGLE = "com.beatwall.lyrics.ACTION_MOOD_PLAYER_TOGGLE"
        const val ACTION_PLAY_PAUSE = "com.beatwall.lyrics.ACTION_MOOD_PLAY_PAUSE"
        const val ACTION_SKIP_NEXT = "com.beatwall.lyrics.ACTION_MOOD_SKIP_NEXT"
        const val ACTION_LOVE_TRACK = "com.beatwall.lyrics.ACTION_MOOD_LOVE_TRACK"
        const val ACTION_MORE_LIKE_THIS = "com.beatwall.lyrics.ACTION_MOOD_MORE_LIKE_THIS"
        const val ACTION_SLEEP_FADE = "com.beatwall.lyrics.ACTION_MOOD_SLEEP_FADE"
        const val EXTRA_MOOD_ID = "mood_id"
        const val EXTRA_PLAYER_ID = "player_id"
        const val EXTRA_ACTION_TYPE = "action_type"
        const val ACTION_TYPE_RADIO = "radio"

        private data class MetroTileSpec(
            val containerId: Int,
            val frontId: Int,
            val backTitleId: Int,
            val backSubId: Int,
            val preset: MoodPreset,
            val reqCode: Int,
            val metroBgRes: Int,
            val fallbackTitle: String,
            val fallbackSub: String
        )

        private val METRO_TILES = listOf(
            MetroTileSpec(R.id.btnWidgetEnergetic, R.id.txtTileEnergeticFront, R.id.txtTileEnergeticBackTitle, R.id.txtTileEnergeticBackSub, MoodPreset.ENERGETIC, 101, R.drawable.widget_metro_tile_crimson, "Zinda · Anirudh", "High-Energy Mix"),
            MetroTileSpec(R.id.btnWidgetDjEdm, R.id.txtTileDjEdmFront, R.id.txtTileDjEdmBackTitle, R.id.txtTileDjEdmBackSub, MoodPreset.DJ_EDM, 102, R.drawable.widget_metro_tile_violet, "Club & EDM", "Bass Drops"),
            MetroTileSpec(R.id.btnWidgetUnplugged, R.id.txtTileUnpluggedFront, R.id.txtTileUnpluggedBackTitle, R.id.txtTileUnpluggedBackSub, MoodPreset.UNPLUGGED, 103, R.drawable.widget_metro_tile_cyan, "Acoustic", "Coke Studio"),
            MetroTileSpec(R.id.btnWidgetHindi, R.id.txtTileHindiFront, R.id.txtTileHindiBackTitle, R.id.txtTileHindiBackSub, MoodPreset.HINDI, 104, R.drawable.widget_metro_tile_sky, "Arijit · KK", "Pritam · Vishal"),
            MetroTileSpec(R.id.btnWidgetOdia, R.id.txtTileOdiaFront, R.id.txtTileOdiaBackTitle, R.id.txtTileOdiaBackSub, MoodPreset.ODIA, 105, R.drawable.widget_metro_tile_gold, "Odia Melodies", "Classic & New"),
            MetroTileSpec(R.id.btnWidgetSambalpuri, R.id.txtTileSambalpuriFront, R.id.txtTileSambalpuriBackTitle, R.id.txtTileSambalpuriBackSub, MoodPreset.SAMBALPURI, 106, R.drawable.widget_metro_tile_crimson, "Rangabati", "Dalkhai Beats"),
            MetroTileSpec(R.id.btnWidgetSouthFolk, R.id.txtTileSouthFront, R.id.txtTileSouthBackTitle, R.id.txtTileSouthBackSub, MoodPreset.SOUTH_FOLK, 107, R.drawable.widget_metro_tile_crimson, "Tamil · Telugu", "Anirudh · DSP"),
            MetroTileSpec(R.id.btnWidgetEnglish, R.id.txtTileEnglishFront, R.id.txtTileEnglishBackTitle, R.id.txtTileEnglishBackSub, MoodPreset.ENGLISH, 108, R.drawable.widget_metro_tile_violet, "Global Hits", "Pop & Indie"),
            MetroTileSpec(R.id.btnWidgetGold2000s, R.id.txtTileGold2000sFront, R.id.txtTileGold2000sBackTitle, R.id.txtTileGold2000sBackSub, MoodPreset.GOLD_2000S, 109, R.drawable.widget_metro_tile_gold, "KK · Sonu", "2000s Bollywood"),
            MetroTileSpec(R.id.btnWidgetSacred, R.id.txtTileSacredFront, R.id.txtTileSacredBackTitle, R.id.txtTileSacredBackSub, MoodPreset.SACRED, 110, R.drawable.widget_metro_tile_gold, "Stotram", "Morning Aarti"),
            MetroTileSpec(R.id.btnWidgetClassical, R.id.txtTileClassicalFront, R.id.txtTileClassicalBackTitle, R.id.txtTileClassicalBackSub, MoodPreset.CLASSICAL, 111, R.drawable.widget_metro_tile_gold, "Ragas · Sitar", "Bansuri · Bach"),
            MetroTileSpec(R.id.btnWidgetSoothing, R.id.txtTileSoothingFront, R.id.txtTileSoothingBackTitle, R.id.txtTileSoothingBackSub, MoodPreset.SOOTHING, 112, R.drawable.widget_metro_tile_cyan, "Ocean · Forest", "Pure Sleep"),
            MetroTileSpec(R.id.btnWidgetShaktiTandav, R.id.txtTileShaktiFront, R.id.txtTileShaktiBackTitle, R.id.txtTileShaktiBackSub, MoodPreset.SHAKTI_TANDAV, 113, R.drawable.widget_metro_tile_crimson, "Shiv Tandav", "Rudra Stotram"),
            MetroTileSpec(R.id.btnWidgetMonsoonDrive, R.id.txtTileDriveFront, R.id.txtTileDriveBackTitle, R.id.txtTileDriveBackSub, MoodPreset.MONSOON_DRIVE, 114, R.drawable.widget_metro_tile_cyan, "Highway Mix", "Monsoon Cruise"),
            MetroTileSpec(R.id.btnWidgetMashups, R.id.txtTileMashupsFront, R.id.txtTileMashupsBackTitle, R.id.txtTileMashupsBackSub, MoodPreset.MASHUPS, 115, R.drawable.widget_metro_tile_orange, "DJ Chetas", "2010s Mashups")
        )

        fun refreshAllWidgets(context: Context, statusOverride: String? = null) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, MoodDialWidgetProvider::class.java))
            for (id in ids) updateWidget(context, mgr, id, statusOverride)
        }

        private fun moodAccentColor(preset: MoodPreset): Int = when (preset) {
            MoodPreset.ENERGETIC -> Color.parseColor("#F97316")
            MoodPreset.DJ_EDM -> Color.parseColor("#EC4899")
            MoodPreset.UNPLUGGED -> Color.parseColor("#14B8A6")
            MoodPreset.HINDI -> Color.parseColor("#38BDF8")
            MoodPreset.ODIA -> Color.parseColor("#F59E0B")
            MoodPreset.SAMBALPURI -> Color.parseColor("#FB7185")
            MoodPreset.SOUTH_FOLK -> Color.parseColor("#EF4444")
            MoodPreset.ENGLISH -> Color.parseColor("#A855F7")
            MoodPreset.GOLD_2000S -> Color.parseColor("#EAB308")
            MoodPreset.SACRED -> Color.parseColor("#FBBF24")
            MoodPreset.CLASSICAL -> Color.parseColor("#C084FC")
            MoodPreset.SOOTHING -> Color.parseColor("#818CF8")
            MoodPreset.SHAKTI_TANDAV -> Color.parseColor("#F43F5E")
            MoodPreset.MONSOON_DRIVE -> Color.parseColor("#2DD4BF")
            MoodPreset.MASHUPS -> Color.parseColor("#FB923C")
            MoodPreset.AUTO_PILOT -> Color.parseColor("#4ADE80")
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

            // 1b. Top-Right Smart Actions: Love (♡/♥), More Like This Radio (∞), Gentle Sleep Fade (☾)
            val nowTitle = SpotifyPrefsStore.getNowPlayingWidgetTitle(context)
            val nowArtist = SpotifyPrefsStore.getNowPlayingWidgetArtist(context)
            val isLoved = !nowTitle.isNullOrBlank() && SpotifyPrefsStore.isTrackLoved(context, nowTitle, nowArtist)
            val searchPi = PendingIntent.getActivity(
                context,
                208,
                Intent(context, MoodSearchActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.btnWidgetSearch, searchPi)

            views.setTextViewText(R.id.btnWidgetLove, if (isLoved) "♥" else "♡")
            views.setTextColor(R.id.btnWidgetLove, if (isLoved) Color.parseColor("#FDA4AF") else Color.parseColor("#E5E5EA"))
            bindSimpleAction(context, views, R.id.btnWidgetLove, ACTION_LOVE_TRACK, 205)

            views.setTextColor(R.id.btnWidgetRadio, if (!nowTitle.isNullOrBlank()) activeTextColor else Color.parseColor("#E5E5EA"))
            bindRadioTap(context, views, R.id.btnWidgetRadio, 206, ytActive)

            val sleepMins = SleepFadeController.getRemainingMinutes(context)
            if (sleepMins > 0) {
                views.setTextViewText(R.id.btnWidgetSleep, "${sleepMins}m")
                views.setTextColor(R.id.btnWidgetSleep, Color.parseColor("#A5B4FC"))
            } else {
                views.setTextViewText(R.id.btnWidgetSleep, "☾")
                views.setTextColor(R.id.btnWidgetSleep, Color.parseColor("#E5E5EA"))
            }
            bindSimpleAction(context, views, R.id.btnWidgetSleep, ACTION_SLEEP_FADE, 207)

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
                if (!nowTitle.isNullOrBlank()) {
                    val shortTitle = if (nowTitle.length > 26) nowTitle.take(25).trimEnd() + "…" else nowTitle
                    "▶ $shortTitle · ${MoodDialMatrix.detectLiveWindow(context).label}"
                } else {
                    MoodDialMatrix.getLiveWidgetSubtitle(context)
                }
            }
            views.setTextViewText(R.id.txtWidgetAutoSub, liveSub)

            // 2b. BeatWall v29.0 — Hero Live Tile Back Face (Up Next from live queue or Circadian DNA)
            val (_, liveQ) = SpotifyMoodEngine.getActiveQueueSnapshot(context)
            val curLow = nowTitle.orEmpty().trim().lowercase()
            val curQIdx = if (curLow.isNotBlank()) liveQ.indexOfFirst { it.title.trim().lowercase() == curLow } else -1
            val nextUp = when {
                curQIdx >= 0 && curQIdx + 1 < liveQ.size -> liveQ[curQIdx + 1]
                liveQ.isNotEmpty() -> liveQ.first()
                else -> null
            }
            if (nextUp != null) {
                views.setTextViewText(R.id.txtWidgetHeroPeekLabel, "UP NEXT · ${liveQ.size} IN QUEUE")
                val upText = "${nextUp.title} · ${nextUp.artist}".let { if (it.length > 34) it.take(33).trimEnd() + "…" else it }
                views.setTextViewText(R.id.txtWidgetHeroPeekTrack, upText)
            } else {
                views.setTextViewText(R.id.txtWidgetHeroPeekLabel, "BEATFLOW · ${MoodDialMatrix.detectLiveWindow(context).label.uppercase()}")
                views.setTextViewText(R.id.txtWidgetHeroPeekTrack, MoodDialMatrix.getLiveWidgetSubtitle(context))
            }

            // 2c. BeatWall v29.1 — Hero Live Tile Face 3 (Live Audio Route & Circadian DNA)
            val routeCtx = SpotifyPrefsStore.getRecentAudioRouteContext(context)
            val routeLabel = when (routeCtx) {
                "CAR" -> "🚗 ANDROID AUTO · HIGHWAY"
                "BUDS" -> "🎧 BUDS · HI-RES SYNC"
                else -> "✦ ${MoodDialMatrix.detectLiveWindow(context).label.uppercase()} · LIVE"
            }
            val dnaSub = SpotifyPrefsStore.getLastDnaLabel(context).ifBlank { MoodDialMatrix.getLiveWidgetSubtitle(context) }
            views.setTextViewText(R.id.txtWidgetHeroRouteLabel, routeLabel)
            views.setTextViewText(R.id.txtWidgetHeroRouteSub, dnaSub)

            // 3. All 15 Asynchronous 2-Line Dark OLED Metro Live Tiles
            val minuteTick = (System.currentTimeMillis() / 60_000L).toInt()
            for (spec in METRO_TILES) {
                val isSelected = activeMoodId == spec.preset.id
                views.setInt(
                    spec.containerId,
                    "setBackgroundResource",
                    if (isSelected) activePillBg else spec.metroBgRes
                )
                val dotColor = moodAccentColor(spec.preset)
                val label = "▪ ${spec.preset.shortLabel}"
                val span = SpannableString(label).apply {
                    setSpan(
                        ForegroundColorSpan(if (isSelected) activeTextColor else dotColor),
                        0,
                        1,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    setSpan(
                        ForegroundColorSpan(if (isSelected) Color.WHITE else Color.parseColor("#E4E4E7")),
                        2,
                        label.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                views.setTextViewText(spec.frontId, span)

                val cachedQ = SpotifyPrefsStore.getCachedMoodQueue(context, spec.preset.id)
                if (cachedQ.isNotEmpty()) {
                    val idx = ((minuteTick + spec.preset.ordinal) and 0x7FFFFFFF) % cachedQ.size
                    val pick = cachedQ[idx]
                    val tTitle = pick.second.ifBlank { spec.fallbackTitle }.let { if (it.length > 16) it.take(15).trimEnd() + "…" else it }
                    val tArtist = pick.third.ifBlank { spec.fallbackSub }.let { if (it.length > 17) it.take(16).trimEnd() + "…" else it }
                    views.setTextViewText(spec.backTitleId, tTitle)
                    views.setTextViewText(spec.backSubId, tArtist)
                } else {
                    views.setTextViewText(spec.backTitleId, spec.fallbackTitle)
                    views.setTextViewText(spec.backSubId, spec.fallbackSub)
                }
                bindTap(context, views, spec.containerId, spec.preset, spec.reqCode, ytActive)
            }

            bindPlayerToggle(context, views, R.id.btnWidgetToggleSpotify, MoodPlayerPref.SPOTIFY, 201)
            bindPlayerToggle(context, views, R.id.btnWidgetToggleYtMusic, MoodPlayerPref.YT_MUSIC, 202)
            bindTap(context, views, R.id.btnWidgetAuto, MoodPreset.AUTO_PILOT, 100, ytActive)

            // 4. Compact Play/Pause (live ⏸ / ▶) + Next (⏭) glass buttons beside Auto-Pilot
            val isCurrentlyPlaying = !nowTitle.isNullOrBlank()
            views.setTextViewText(R.id.btnWidgetPlayPause, if (isCurrentlyPlaying) "❚❚" else "▶")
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

        private fun bindRadioTap(
            context: Context,
            views: RemoteViews,
            viewId: Int,
            reqCode: Int,
            useActivityTrampoline: Boolean
        ) {
            val pi = if (useActivityTrampoline) {
                val intent = Intent(context, MoodLaunchActivity::class.java).apply {
                    putExtra(EXTRA_ACTION_TYPE, ACTION_TYPE_RADIO)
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
                    action = ACTION_MORE_LIKE_THIS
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
