package com.beatwall.lyrics.spotify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import android.widget.Toast
import com.beatwall.lyrics.MainActivity
import com.beatwall.lyrics.MediaSessionTracker
import com.beatwall.lyrics.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BeatWall v31.3.0 — Flagship One UI 8 + Album-Tinted Glass Orb Deck Widget.
 *
 * Two separated translucent frosted glass cards dynamically tinted to the playing album art:
 * 1) Top BeatFlow Command Pill: Rounded album art, steady BeatFlow/mood title, compact Spotify/YT chip,
 *    circular Search button, Skip Next, and album-pastel rounded-square Play/Pause button.
 * 2) Bottom 4x2 One UI Circular Orb Deck: BeatFlow, Bhakti, Sambalpuri, 2000s, Drive, Shakti, Odia, More.
 */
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
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            SleepFadeController.ensureResumedIfActive(appCtx)
            refreshAllWidgets(appCtx)
        }
    }

    internal fun dispatchWidgetAction(receiver: android.content.BroadcastReceiver, context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())

        when (intent.action) {
            ACTION_PLAYER_TOGGLE -> {
                val target = if (intent.hasExtra(EXTRA_PLAYER_ID)) {
                    MoodPlayerPref.fromId(intent.getIntExtra(EXTRA_PLAYER_ID, MoodPlayerPref.SPOTIFY.id))
                } else {
                    if (isYtMusicActive(appCtx)) MoodPlayerPref.SPOTIFY else MoodPlayerPref.YT_MUSIC
                }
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
                val finishPending = guardPendingResult(receiver.goAsync(), mainHandler)
                SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(appCtx)
                SpotifyPrefsStore.setActiveMoodId(appCtx, preset.id)
                refreshAllWidgets(appCtx, statusOverride = "Rolling ${preset.shortLabel}…")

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
                val finishPending = guardPendingResult(receiver.goAsync(), mainHandler)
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
                val finishPending = guardPendingResult(receiver.goAsync(), mainHandler)
                SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(appCtx)
                refreshAllWidgets(appCtx, statusOverride = "Seeding Radio ∞…")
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
                    if (!widgetPlayInFlight.compareAndSet(false, true)) return
                    val finishPending = guardPendingResult(receiver.goAsync(), mainHandler)
                    SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(appCtx)
                    refreshAllWidgets(appCtx, statusOverride = "Resuming playback…")
                    SpotifyMoodEngine.appIoScope.launch {
                        try {
                            val resumed = SpotifyMoodEngine.resumePausedSpotifyPlayback(appCtx)
                            if (resumed) {
                                delay(350L)
                                refreshAllWidgets(appCtx)
                            } else {
                                SpotifyPrefsStore.setActiveMoodId(appCtx, MoodPreset.AUTO_PILOT.id)
                                refreshAllWidgets(appCtx, statusOverride = "Starting BeatFlow…")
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
                            widgetPlayInFlight.set(false)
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
        private val widgetPlayInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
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

        private data class PrimaryOrbSpec(
            val containerId: Int,
            val imageId: Int,
            val labelId: Int,
            val preset: MoodPreset,
            val label: String,
            val icon: WidgetOrbRenderer.OrbIcon,
            val colorA: Int,
            val colorB: Int,
            val reqCode: Int
        )

        private val PRIMARY_ORBS = listOf(
            PrimaryOrbSpec(R.id.orbBeatFlow, R.id.imgOrbBeatFlow, R.id.txtOrbBeatFlow, MoodPreset.AUTO_PILOT, "BeatFlow", WidgetOrbRenderer.OrbIcon.BEATFLOW, 0xFFD97706.toInt(), 0xFF78350F.toInt(), 100),
            PrimaryOrbSpec(R.id.orbBhakti, R.id.imgOrbBhakti, R.id.txtOrbBhakti, MoodPreset.SACRED, "Bhakti", WidgetOrbRenderer.OrbIcon.BHAKTI, 0xFFF59E0B.toInt(), 0xFFB45309.toInt(), 110),
            PrimaryOrbSpec(R.id.orbSambalpuri, R.id.imgOrbSambalpuri, R.id.txtOrbSambalpuri, MoodPreset.SAMBALPURI, "Sambalpuri", WidgetOrbRenderer.OrbIcon.SAMBALPURI, 0xFFE11D48.toInt(), 0xFF881337.toInt(), 106),
            PrimaryOrbSpec(R.id.orbGold2000s, R.id.imgOrbGold2000s, R.id.txtOrbGold2000s, MoodPreset.GOLD_2000S, "2000s", WidgetOrbRenderer.OrbIcon.GOLD_2000S, 0xFFEAB308.toInt(), 0xFF854D0E.toInt(), 109),
            PrimaryOrbSpec(R.id.orbDrive, R.id.imgOrbDrive, R.id.txtOrbDrive, MoodPreset.MONSOON_DRIVE, "Drive", WidgetOrbRenderer.OrbIcon.DRIVE, 0xFF0284C7.toInt(), 0xFF1E3A8A.toInt(), 114),
            PrimaryOrbSpec(R.id.orbShakti, R.id.imgOrbShakti, R.id.txtOrbShakti, MoodPreset.SHAKTI_TANDAV, "Shakti", WidgetOrbRenderer.OrbIcon.SHAKTI, 0xFFEA580C.toInt(), 0xFF991B1B.toInt(), 113),
            PrimaryOrbSpec(R.id.orbOdia, R.id.imgOrbOdia, R.id.txtOrbOdia, MoodPreset.ODIA, "Odia", WidgetOrbRenderer.OrbIcon.ODIA, 0xFF0D9488.toInt(), 0xFF115E59.toInt(), 105)
        )

        private val SECONDARY_MOOD_IDS = setOf(
            MoodPreset.VEDIC_MANTRAS.id,
            MoodPreset.MASHUPS.id,
            MoodPreset.DJ_EDM.id,
            MoodPreset.CLASSICAL.id,
            MoodPreset.UNPLUGGED.id,
            MoodPreset.SOOTHING.id,
            MoodPreset.HINDI.id,
            MoodPreset.SOUTH_FOLK.id,
            MoodPreset.ENGLISH.id,
            MoodPreset.ENERGETIC.id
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
            val liveAccent = SpotifyPrefsStore.getNowPlayingWidgetAccent(context)

            val liveState = MediaSessionTracker.getInstance(context).getCurrentState()
            val nowTitle = liveState?.title?.takeIf { it.isNotBlank() }
                ?: SpotifyPrefsStore.getNowPlayingWidgetTitle(context)
            val nowArtist = liveState?.artist?.takeIf { it.isNotBlank() }
                ?: SpotifyPrefsStore.getNowPlayingWidgetArtist(context)
            val isCurrentlyPlaying = liveState?.isPlaying ?: !nowTitle.isNullOrBlank()
            val coverArt = liveState?.processedArt?.coverArt?.takeIf { !it.isRecycled }

            // 1. Dynamic Album-Tinted Frosted Glass Backgrounds (Two Separated Floating Cards)
            // BeatWall v31.5: Slimmed to 240x60 & 240x140 (smooth gradients upscale cleanly) to stay well under One UI 1 MB Binder cap.
            views.setImageViewBitmap(
                R.id.imgWidgetTopGlass,
                WidgetOrbRenderer.renderGlassCard(240, 60, 20f, liveAccent)
            )
            views.setImageViewBitmap(
                R.id.imgWidgetDeckGlass,
                WidgetOrbRenderer.renderGlassCard(240, 140, 22f, liveAccent)
            )

            // 2. Top Command Pill: Rounded Album Art + Steady Title + Compact Player Chip + Controls
            views.setImageViewBitmap(
                R.id.imgWidgetAlbumArt,
                WidgetOrbRenderer.renderRoundedAlbumArt(coverArt, liveAccent, 112)
            )
            val openAppPi = PendingIntent.getActivity(
                context,
                210,
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.imgWidgetAlbumArt, openAppPi)

            val activePreset = if (activeMoodId.isBlank()) MoodPreset.AUTO_PILOT else MoodPreset.fromId(activeMoodId)
            val windowLabel = MoodDialMatrix.detectLiveWindow(context).label
            val hasLiveTrack = !nowTitle.isNullOrBlank()
            val inBeatWallQueue = hasLiveTrack && SpotifyMoodEngine.isTrackInActiveQueue(context, nowTitle)
            val isExternalTrack = !ytActive && hasLiveTrack && !inBeatWallQueue
            val showPresetHighlight = !isExternalTrack

            val heroTitle = statusOverride ?: when {
                hasLiveTrack && (isCurrentlyPlaying || isExternalTrack || ytActive) -> nowTitle!!
                activePreset == MoodPreset.AUTO_PILOT -> "BeatFlow · $windowLabel"
                else -> activePreset.shortLabel
            }
            views.setTextViewText(R.id.txtWidgetHeroTitle, heroTitle)

            val presetChipLabel = if (activePreset == MoodPreset.AUTO_PILOT) "BeatFlow" else activePreset.shortLabel
            val heroSub = when {
                !nowArtist.isNullOrBlank() && hasLiveTrack && inBeatWallQueue && !ytActive -> "$nowArtist · $presetChipLabel"
                !nowArtist.isNullOrBlank() -> nowArtist
                hasLiveTrack && heroTitle != nowTitle -> nowTitle!!
                else -> "Tap any orb"
            }
            views.setTextViewText(R.id.txtWidgetHeroSub, heroSub)
            bindTap(context, views, R.id.btnWidgetHeroArea, MoodPreset.AUTO_PILOT, 199, ytActive)

            // Compact Player Switcher Chip (tap toggles Spotify <-> YT Music cleanly)
            if (ytActive) {
                views.setTextViewText(R.id.btnWidgetPlayerChip, "● YT Music")
                views.setTextColor(R.id.btnWidgetPlayerChip, Color.parseColor("#FCA5A5"))
            } else {
                views.setTextViewText(R.id.btnWidgetPlayerChip, "● Spotify")
                views.setTextColor(R.id.btnWidgetPlayerChip, Color.parseColor("#86EFAC"))
            }
            bindSimpleAction(context, views, R.id.btnWidgetPlayerChip, ACTION_PLAYER_TOGGLE, 201)

            // Right-side controls: Circular Search + Next + Lush Rounded-Square Play/Pause
            val searchPi = PendingIntent.getActivity(
                context,
                208,
                Intent(context, MoodSearchActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.btnWidgetSearch, searchPi)
            bindSimpleAction(context, views, R.id.btnWidgetNext, ACTION_SKIP_NEXT, 204)

            views.setImageViewBitmap(
                R.id.btnWidgetPlayPause,
                WidgetOrbRenderer.renderPlayPauseButton(isCurrentlyPlaying, liveAccent, 104)
            )
            bindSimpleAction(context, views, R.id.btnWidgetPlayPause, ACTION_PLAY_PAUSE, 203)

            // 3. Bottom 4x2 One UI Circular Orb Deck (7 Pinned Core Orbs + More Sheet)
            val isAutoActive = showPresetHighlight && (activeMoodId.isBlank() || activeMoodId == MoodPreset.AUTO_PILOT.id)
            for (spec in PRIMARY_ORBS) {
                val isSelected = showPresetHighlight && if (spec.preset == MoodPreset.AUTO_PILOT) isAutoActive else (activeMoodId == spec.preset.id)
                views.setImageViewBitmap(
                    spec.imageId,
                    WidgetOrbRenderer.renderMoodOrb(
                        icon = spec.icon,
                        primaryColor = spec.colorA,
                        secondaryColor = spec.colorB,
                        isActive = isSelected,
                        sizePx = 104
                    )
                )
                views.setTextViewText(spec.labelId, spec.label)
                views.setTextColor(spec.labelId, if (isSelected) Color.WHITE else Color.parseColor("#E4E4E7"))
                bindTap(context, views, spec.containerId, spec.preset, spec.reqCode, ytActive)
            }

            // Slot 8: "More" Orb (glows gently if one of the 9 secondary moods is currently active)
            val isSecondaryActive = showPresetHighlight && (activeMoodId in SECONDARY_MOOD_IDS)
            views.setImageViewBitmap(
                R.id.imgOrbMore,
                WidgetOrbRenderer.renderMoodOrb(
                    icon = WidgetOrbRenderer.OrbIcon.MORE,
                    primaryColor = 0xFF64748B.toInt(),
                    secondaryColor = 0xFF334155.toInt(),
                    isActive = isSecondaryActive,
                    sizePx = 104
                )
            )
            views.setTextColor(R.id.txtOrbMore, if (isSecondaryActive) Color.WHITE else Color.parseColor("#E4E4E7"))
            val morePi = PendingIntent.getActivity(
                context,
                209,
                Intent(context, MoodMoreSheetActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.orbMore, morePi)

            try {
                mgr.updateAppWidget(widgetId, views)
            } catch (_: Throwable) {
                // Guard against rare Samsung One UI Binder TransactionTooLargeException
            }
        }

        private fun bindSimpleAction(context: Context, views: RemoteViews, viewId: Int, actionStr: String, reqCode: Int) {
            val intent = Intent(context, MoodDialActionReceiver::class.java).apply {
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
                val intent = Intent(context, MoodDialActionReceiver::class.java).apply {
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

/** Non-exported receiver handling internal widget PendingIntent actions so external apps cannot trigger them. */
class MoodDialActionReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        MoodDialWidgetProvider().dispatchWidgetAction(this, context, intent)
    }
}
