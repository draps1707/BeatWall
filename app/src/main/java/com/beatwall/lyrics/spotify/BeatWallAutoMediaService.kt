package com.beatwall.lyrics.spotify

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.widget.Toast
import androidx.media.MediaBrowserServiceCompat
import com.beatwall.lyrics.ActiveTrackState
import com.beatwall.lyrics.MediaSessionTracker
import com.beatwall.lyrics.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * BeatWall v26.3 — Android Auto Pro UI Edition
 *
 * - Crisp monochrome vector icons for Drive & Moods top tabs (no white blocks!)
 * - 3-tile zero-scroll Drive row (Auto-Pilot · More Like This · Clock-Smart Now Pick)
 * - Dark-glass obsidian editorial tile artwork with subtle glowing accent rings
 * - Live MediaSessionTracker mirror on Now Playing: real album art, live title/artist,
 *   moving seek bar, Prev/Play-Pause/Next controls, plus custom ♥ Love & ∞ Radio buttons!
 */
class BeatWallAutoMediaService : MediaBrowserServiceCompat(), MediaSessionTracker.Listener {

    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var tracker: MediaSessionTracker
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val iconCache = ConcurrentHashMap<String, Bitmap>()
    @Volatile private var isRollingCommand = false
    @Volatile private var activeCommandJob: Job? = null
    private val commandSeq = AtomicLong(0L)
    private var currentTrackLoved = false
    private var lastMirroredTrackKey = ""
    private var cachedAutoArtKey = ""
    private var cachedAutoArtBmp: Bitmap? = null
    private var activeMoodColorA: Int = 0xFF059669.toInt()
    private var activeMoodColorB: Int = 0xFF06B6D4.toInt()
    private var activeMoodMonogram: String = "▶"
    private var transientStatusText: String? = null
    private var transientStatusTrackKey = ""
    private val clearTransientStatusRunnable = Runnable {
        transientStatusText = null
        transientStatusTrackKey = ""
        tracker.getCurrentState()?.let { mirrorTrackState(it) }
    }
    private val playbackWatchdogRunnable = Runnable {
        val live = tracker.getCurrentState()
        if (live != null && live.isPlaying) {
            mirrorTrackState(live)
        } else {
            updateSessionStatus(
                live?.title?.ifBlank { "BeatWall MoodDial" } ?: "BeatWall MoodDial",
                "Spotify asleep — tap Play or open Spotify",
                PlaybackStateCompat.STATE_PAUSED,
                null
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        tracker = MediaSessionTracker.getInstance(applicationContext)
        mediaSession = MediaSessionCompat(this, "BeatWallAutoSession").apply {
            setCallback(sessionCallback)
            setPlaybackState(buildPlaybackState(PlaybackStateCompat.STATE_PAUSED, 0L, null))
            val bootArt = getMoodCoverBitmap("boot_auto_pilot", "▶", activeMoodColorA, activeMoodColorB)
            setMetadata(
                MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, "BeatWall MoodDial")
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "Tap Auto-Pilot to drive")
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "BeatWall Drive")
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bootArt)
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_ART, bootArt)
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bootArt)
                    .build()
            )
            isActive = true
        }
        sessionToken = mediaSession.sessionToken
        SpotifyMoodEngine.onActiveQueueChanged = { label, items ->
            pushQueueToSession(label, items)
        }
        val (savedLabel, savedQueue) = SpotifyMoodEngine.getActiveQueueSnapshot(applicationContext)
        if (savedQueue.isNotEmpty()) pushQueueToSession(savedLabel, savedQueue)
        tracker.addListener(this)
        tracker.getCurrentState()?.let { mirrorTrackState(it) }
    }

    override fun onDestroy() {
        SpotifyMoodEngine.onActiveQueueChanged = null
        mainHandler.removeCallbacks(clearTransientStatusRunnable)
        mainHandler.removeCallbacks(playbackWatchdogRunnable)
        tracker.removeListener(this)
        serviceScope.cancel()
        mediaSession.isActive = false
        mediaSession.release()
        cachedAutoArtBmp?.let { try { if (!it.isRecycled) it.recycle() } catch (_: Throwable) {} }
        cachedAutoArtBmp = null
        cachedAutoArtKey = ""
        for (bmp in iconCache.values) {
            try { if (!bmp.isRecycled) bmp.recycle() } catch (_: Throwable) {}
        }
        iconCache.clear()
        super.onDestroy()
    }

    override fun onTrackStateChanged(state: ActiveTrackState?) {
        if (state == null || isRollingCommand) return
        mirrorTrackState(state)
    }

    private fun mirrorTrackState(state: ActiveTrackState) {
        mainHandler.post {
            val trackKey = "${state.title.trim().lowercase(Locale.US)}|${state.artist.trim().lowercase(Locale.US)}"
            if (trackKey != lastMirroredTrackKey) {
                lastMirroredTrackKey = trackKey
                currentTrackLoved = state.title.isNotBlank() &&
                    SpotifyPrefsStore.isTrackLoved(applicationContext, state.title, state.artist)
                if (transientStatusTrackKey.isNotEmpty() && transientStatusTrackKey != trackKey) {
                    mainHandler.removeCallbacks(clearTransientStatusRunnable)
                    transientStatusText = null
                    transientStatusTrackKey = ""
                }
            }
            if (state.isPlaying) {
                mainHandler.removeCallbacks(playbackWatchdogRunnable)
            }
            val displaySubtitle = transientStatusText ?: state.artist.ifBlank { "BeatWall Drive" }
            val albumLabel = resolveAlbumLabel(state.title)
            val metaBuilder = MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, state.title.ifBlank { "BeatWall MoodDial" })
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, displaySubtitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, albumLabel)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, state.durationMs.coerceAtLeast(0L))
            val artBmp = getVibrantNowPlayingArt(state)
            metaBuilder
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artBmp)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ART, artBmp)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, artBmp)
            mediaSession.setMetadata(metaBuilder.build())
            val pbState = if (state.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
            mediaSession.setPlaybackState(buildPlaybackState(pbState, state.currentPositionMs(), null))
        }
    }

    /** Shows immediate unmistakable feedback right on the Android Auto Now Playing screen (since car screens hide phone Toasts). */
    private fun flashAutoStatus(statusText: String, durationMs: Long = 2800L) {
        mainHandler.post {
            mainHandler.removeCallbacks(clearTransientStatusRunnable)
            transientStatusText = statusText
            transientStatusTrackKey = lastMirroredTrackKey
            val live = tracker.getCurrentState()
            if (live != null && live.title.isNotBlank()) {
                val metaBuilder = MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, live.title)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, statusText)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, resolveAlbumLabel(live.title))
                    .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, live.durationMs.coerceAtLeast(0L))
                val artBmp = getVibrantNowPlayingArt(live)
                metaBuilder
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artBmp)
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_ART, artBmp)
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, artBmp)
                mediaSession.setMetadata(metaBuilder.build())
                val pbState = if (live.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
                mediaSession.setPlaybackState(buildPlaybackState(pbState, live.currentPositionMs(), null))
            } else {
                updateSessionStatus("BeatWall MoodDial", statusText, PlaybackStateCompat.STATE_PAUSED)
            }
            mainHandler.postDelayed(clearTransientStatusRunnable, durationMs)
        }
    }

    private fun resolveAlbumLabel(title: String): String {
        val cachedAlbum = SpotifyMoodEngine.lookupCachedTrackMeta(title)?.albumName?.trim().orEmpty()
        if (cachedAlbum.isNotBlank()) return cachedAlbum
        return SpotifyPrefsStore.getLastDnaLabel(applicationContext).ifBlank { "BeatWall MoodDial" }
    }

    private fun pushQueueToSession(queueTitle: String, items: List<QueueTrackItem>) {
        mainHandler.post {
            try {
                val queueItems = items.mapIndexed { idx, item ->
                    val desc = MediaDescriptionCompat.Builder()
                        .setMediaId(item.uri)
                        .setTitle(item.title.ifBlank { "Track ${idx + 1}" })
                        .setSubtitle(item.artist)
                        .build()
                    MediaSessionCompat.QueueItem(desc, idx.toLong())
                }
                mediaSession.setQueueTitle(queueTitle)
                mediaSession.setQueue(queueItems)
            } catch (_: Throwable) {}
        }
    }

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?
    ): BrowserRoot {
        val extras = Bundle().apply {
            putBoolean(CONTENT_STYLE_SUPPORTED, true)
            putInt(CONTENT_STYLE_BROWSABLE_HINT, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(CONTENT_STYLE_PLAYABLE_HINT, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putBoolean(BROWSER_SERVICE_EXTRAS_KEY_SEARCH_SUPPORTED, true)
        }
        return BrowserRoot(ROOT_ID, extras)
    }

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>
    ) {
        val items = mutableListOf<MediaBrowserCompat.MediaItem>()
        when (parentId) {
            ROOT_ID -> {
                items.add(buildBrowsableTab(TAB_DRIVE, "Drive", R.drawable.ic_auto_tab_drive))
                items.add(buildBrowsableTab(TAB_MOODS, "Moods", R.drawable.ic_auto_tab_moods))
            }
            TAB_DRIVE -> {
                val window = MoodDialMatrix.detectLiveWindow(applicationContext)
                items.add(
                    buildPlayableItem(
                        mediaId = "$PREFIX_MOOD${MoodPreset.AUTO_PILOT.id}",
                        title = "Auto-Pilot",
                        subtitle = "${window.label} Drive",
                        monogram = "▶",
                        accentColor = 0xFF059669.toInt(),
                        secondaryColor = 0xFF06B6D4.toInt()
                    )
                )
                items.add(
                    buildPlayableItem(
                        mediaId = ACTION_RADIO,
                        title = "More Like This",
                        subtitle = "24 Similar Tracks",
                        monogram = "∞",
                        accentColor = 0xFF2563EB.toInt(),
                        secondaryColor = 0xFF9333EA.toInt()
                    )
                )
                val pick = pickSmartDriveMood(window)
                items.add(
                    buildPlayableItem(
                        mediaId = "$PREFIX_MOOD${pick.preset.id}",
                        title = "Now: ${pick.preset.shortLabel}",
                        subtitle = pick.subtitle,
                        monogram = pick.monogram,
                        accentColor = pick.accentColor,
                        secondaryColor = pick.secondaryColor
                    )
                )
            }
            TAB_MOODS -> {
                for (entry in MOOD_CARDS) {
                    items.add(
                        buildPlayableItem(
                            mediaId = "$PREFIX_MOOD${entry.preset.id}",
                            title = entry.preset.shortLabel,
                            subtitle = entry.subtitle,
                            monogram = entry.monogram,
                            accentColor = entry.accentColor,
                            secondaryColor = entry.secondaryColor
                        )
                    )
                }
            }
        }
        result.sendResult(items)
    }

    private val sessionCallback = object : MediaSessionCompat.Callback() {
        override fun onPlay() {
            val cur = tracker.getCurrentState()
            if (cur != null && !cur.isPlaying && cur.title.isNotBlank()) {
                tracker.togglePlayPause()
            } else {
                triggerDriveMood(MoodPreset.AUTO_PILOT)
            }
        }

        override fun onPause() {
            tracker.pauseIfPlaying()
        }

        override fun onSkipToNext() {
            val cur = tracker.getCurrentState()
            if (cur != null && cur.isPlaying && !cur.isNotebookLm && cur.artist.isNotBlank()) {
                val pos = cur.currentPositionMs()
                if (pos in 1_000L..12_000L) {
                    SpotifyPrefsStore.recordQuickSkipArtist(applicationContext, cur.artist)
                }
            }
            tracker.skipToNext()
        }

        override fun onSkipToPrevious() {
            tracker.skipToPrevious()
        }

        override fun onSeekTo(pos: Long) {
            tracker.seekTo(pos)
        }

        override fun onSkipToQueueItem(id: Long) {
            val idx = id.toInt()
            val (_, items) = SpotifyMoodEngine.getActiveQueueSnapshot(applicationContext)
            val targetTitle = items.getOrNull(idx)?.title?.ifBlank { "Track ${idx + 1}" } ?: "Track ${idx + 1}"
            val seq = commandSeq.incrementAndGet()
            activeCommandJob?.cancel()
            isRollingCommand = true
            mainHandler.removeCallbacks(playbackWatchdogRunnable)
            updateSessionStatus("Loading $targetTitle...", "BeatWall Queue", PlaybackStateCompat.STATE_BUFFERING)
            activeCommandJob = serviceScope.launch {
                val ok = try {
                    SpotifyMoodEngine.playQueueTrackAt(applicationContext, idx)
                } finally {
                    if (commandSeq.get() == seq) isRollingCommand = false
                }
                if (commandSeq.get() != seq) return@launch
                mainHandler.post {
                    if (commandSeq.get() != seq) return@post
                    if (ok) {
                        val live = tracker.getCurrentState()
                        if (live != null && live.isPlaying) {
                            mirrorTrackState(live)
                        } else {
                            updateSessionStatus(targetTitle, "Starting playback...", PlaybackStateCompat.STATE_BUFFERING)
                            mainHandler.postDelayed(playbackWatchdogRunnable, 5000L)
                        }
                    } else {
                        updateSessionStatus(
                            targetTitle,
                            "Spotify asleep — tap Play or open Spotify",
                            PlaybackStateCompat.STATE_ERROR,
                            "Spotify asleep — tap Play or open Spotify"
                        )
                    }
                }
            }
        }

        override fun onCustomAction(action: String?, extras: Bundle?) {
            when (action) {
                CUSTOM_ACTION_LOVE -> triggerDriveLove()
                CUSTOM_ACTION_RADIO -> triggerDriveRadio()
                CUSTOM_ACTION_DISLIKE -> triggerDriveDislike()
            }
        }

        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
            val id = mediaId ?: return
            when {
                id == ACTION_RADIO -> triggerDriveRadio()
                id == ACTION_LOVE -> triggerDriveLove()
                id.startsWith(PREFIX_MOOD) -> {
                    val preset = MoodPreset.fromId(id.removePrefix(PREFIX_MOOD))
                    triggerDriveMood(preset)
                }
                else -> triggerDriveMood(MoodPreset.AUTO_PILOT)
            }
        }

        override fun onPlayFromSearch(query: String?, extras: Bundle?) {
            val clean = query?.trim().orEmpty()
            if (clean.isBlank()) {
                triggerDriveMood(MoodPreset.AUTO_PILOT)
                return
            }
            val matchedPreset = matchVoicePreset(clean)
            if (matchedPreset != null) {
                triggerDriveMood(matchedPreset)
            } else {
                triggerDriveSearch(clean)
            }
        }
    }

    private fun triggerDriveMood(preset: MoodPreset) {
        val appCtx = applicationContext
        val seq = commandSeq.incrementAndGet()
        activeCommandJob?.cancel()
        isRollingCommand = true
        applyMoodPalette(preset)
        SpotifyPrefsStore.setAudioRouteContext(appCtx, "CAR")
        SpotifyPrefsStore.setActiveMoodId(appCtx, preset.id)
        updateSessionStatus("Rolling ${preset.shortLabel}...", "BeatWall Drive", PlaybackStateCompat.STATE_BUFFERING)

        activeCommandJob = serviceScope.launch {
            val res = try {
                SpotifyMoodEngine.triggerMood(appCtx, preset)
            } finally {
                if (commandSeq.get() == seq) isRollingCommand = false
            }
            if (commandSeq.get() != seq) return@launch
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            finishAutoAction(seq, preset.shortLabel, res)
        }
    }

    private fun triggerDriveRadio() {
        val appCtx = applicationContext
        val seq = commandSeq.incrementAndGet()
        activeCommandJob?.cancel()
        isRollingCommand = true
        activeMoodColorA = 0xFF2563EB.toInt()
        activeMoodColorB = 0xFF9333EA.toInt()
        activeMoodMonogram = "∞"
        SpotifyPrefsStore.setAudioRouteContext(appCtx, "CAR")
        updateSessionStatus("Seeding Radio ∞...", "BeatWall Drive", PlaybackStateCompat.STATE_BUFFERING)

        activeCommandJob = serviceScope.launch {
            val res = try {
                SpotifyMoodEngine.triggerMoreLikeThis(appCtx)
            } finally {
                if (commandSeq.get() == seq) isRollingCommand = false
            }
            if (commandSeq.get() != seq) return@launch
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            finishAutoAction(seq, "More Like This", res)
        }
    }

    private fun triggerDriveLove() {
        val appCtx = applicationContext
        val live = tracker.getCurrentState()
        if (live != null && live.title.isNotBlank()) {
            // Instant tactile feedback on car screen: fill heart immediately & show saving banner
            currentTrackLoved = true
            flashAutoStatus("♥ Saving to Liked Songs...", 3500L)
        } else {
            flashAutoStatus("Play a song first to Love ♡", 2600L)
            return
        }
        serviceScope.launch {
            val res = SpotifyMoodEngine.loveCurrentTrack(appCtx)
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            currentTrackLoved = res.success
            flashAutoStatus(res.message, 3000L)
            mainHandler.post {
                Toast.makeText(appCtx, res.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun triggerDriveDislike() {
        val appCtx = applicationContext
        val live = tracker.getCurrentState()
        if (live == null || live.title.isBlank()) {
            flashAutoStatus("Play a song first to Dislike & Skip", 2600L)
            return
        }
        currentTrackLoved = false
        flashAutoStatus("👎 Muted & skipping...", 2400L)
        serviceScope.launch {
            val res = SpotifyMoodEngine.dislikeCurrentTrack(appCtx)
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            flashAutoStatus(res.message, 2600L)
            mainHandler.post {
                Toast.makeText(appCtx, res.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun triggerDriveSearch(query: String) {
        val appCtx = applicationContext
        val seq = commandSeq.incrementAndGet()
        activeCommandJob?.cancel()
        isRollingCommand = true
        SpotifyPrefsStore.setAudioRouteContext(appCtx, "CAR")
        SpotifyPrefsStore.recordRecentSearch(appCtx, query)
        updateSessionStatus("Searching '$query'...", "BeatWall Drive", PlaybackStateCompat.STATE_BUFFERING)

        activeCommandJob = serviceScope.launch {
            val res = try {
                SpotifyMoodEngine.triggerCustomSearch(appCtx, query)
            } finally {
                if (commandSeq.get() == seq) isRollingCommand = false
            }
            if (commandSeq.get() != seq) return@launch
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            finishAutoAction(seq, query, res)
        }
    }

    private fun finishAutoAction(seq: Long, title: String, res: MoodLaunchResult) {
        if (commandSeq.get() != seq) return
        mainHandler.post {
            if (commandSeq.get() != seq) return@post
            mainHandler.removeCallbacks(playbackWatchdogRunnable)
            if (res.success) {
                val live = tracker.getCurrentState()
                if (live != null && live.isPlaying && live.title.isNotBlank()) {
                    mirrorTrackState(live)
                    flashAutoStatus(res.message, 2600L)
                } else {
                    // NEVER fake STATE_PLAYING (speed=1f) while silent — show STATE_BUFFERING until Spotify emits real audio!
                    updateSessionStatus(title, res.message, PlaybackStateCompat.STATE_BUFFERING)
                    mainHandler.postDelayed(playbackWatchdogRunnable, 5000L)
                }
            } else {
                updateSessionStatus(title, res.message, PlaybackStateCompat.STATE_ERROR, res.message)
            }
            Toast.makeText(applicationContext, res.message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateSessionStatus(
        title: String,
        subtitle: String,
        state: Int,
        errorMessage: String? = null
    ) {
        mainHandler.post {
            val coverArt = getMoodCoverBitmap(
                "status_${activeMoodMonogram}_${activeMoodColorA}_${activeMoodColorB}",
                activeMoodMonogram,
                activeMoodColorA,
                activeMoodColorB
            )
            mediaSession.setMetadata(
                MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "BeatWall MoodDial")
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, coverArt)
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_ART, coverArt)
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, coverArt)
                    .build()
            )
            mediaSession.setPlaybackState(buildPlaybackState(state, 0L, errorMessage))
        }
    }

    private fun applyMoodPalette(preset: MoodPreset) {
        val spec = MOOD_CARDS.firstOrNull { it.preset == preset }
        if (spec != null) {
            activeMoodColorA = spec.accentColor
            activeMoodColorB = spec.secondaryColor
            activeMoodMonogram = spec.monogram
        } else {
            activeMoodColorA = 0xFF059669.toInt()
            activeMoodColorB = 0xFF06B6D4.toInt()
            activeMoodMonogram = "▶"
        }
    }

    private fun buildPlaybackState(state: Int, positionMs: Long, errorMessage: String?): PlaybackStateCompat {
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM or
            PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or
            PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH
        val speed = if (state == PlaybackStateCompat.STATE_PLAYING) 1.0f else 0.0f
        val builder = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(state, positionMs.coerceAtLeast(0L), speed)
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_LOVE,
                    if (currentTrackLoved) "Loved ♥" else "Love Track",
                    if (currentTrackLoved) R.drawable.ic_auto_love else R.drawable.ic_auto_love_outline
                ).build()
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_RADIO,
                    "More Like This",
                    R.drawable.ic_auto_radio
                ).build()
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_DISLIKE,
                    "Dislike & Skip",
                    R.drawable.ic_auto_dislike
                ).build()
            )
        if (!errorMessage.isNullOrBlank()) {
            builder.setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR, errorMessage)
        }
        return builder.build()
    }

    private fun matchVoicePreset(raw: String): MoodPreset? {
        val low = raw.lowercase(Locale.US)
        return when {
            "mashup" in low || "medley" in low || "chetas" in low -> MoodPreset.MASHUPS
            "long drive" in low || "monsoon" in low || "rain" in low || "highway" in low -> MoodPreset.MONSOON_DRIVE
            "auto" in low || "drive" in low || "pilot" in low -> MoodPreset.AUTO_PILOT
            "sambalpuri" in low || "rangabati" in low -> MoodPreset.SAMBALPURI
            "south" in low || "telugu" in low || "tamil" in low -> MoodPreset.SOUTH_FOLK
            "2000" in low || "gold" in low || "nostalgia" in low -> MoodPreset.GOLD_2000S
            "odia" in low || "oriya" in low -> MoodPreset.ODIA
            "shakti" in low || "tandav" in low || "rudra" in low || "aigiri" in low || "agam" in low || "samarpit" in low -> MoodPreset.SHAKTI_TANDAV
            "sacred" in low || "temple" in low || "prabhati" in low || "bhikari" in low || "bhajan" in low || "devotional" in low -> MoodPreset.SACRED
            "classical" in low || "raga" in low || "raag" in low -> MoodPreset.CLASSICAL
            "unplugged" in low || "acoustic" in low -> MoodPreset.UNPLUGGED
            "soothing" in low || "calm" in low || "sleep" in low -> MoodPreset.SOOTHING
            "edm" in low || "dj" in low || "party" in low -> MoodPreset.DJ_EDM
            "energetic" in low || "energy" in low || "workout" in low -> MoodPreset.ENERGETIC
            "hindi" in low || "bollywood" in low -> MoodPreset.HINDI
            "english" in low -> MoodPreset.ENGLISH
            else -> null
        }
    }

    private fun pickSmartDriveMood(window: CircadianWindow): DrivePick {
        return when (window) {
            CircadianWindow.DAWN_WAKEUP ->
                DrivePick(MoodPreset.SACRED, "Prabhati Bhakti", "ॐ", 0xFFD97706.toInt(), 0xFFFBBF24.toInt())
            CircadianWindow.MORNING_FOCUS ->
                DrivePick(MoodPreset.SHAKTI_TANDAV, "Shakti & Tandav", "🔱", 0xFFB91C1C.toInt(), 0xFFF59E0B.toInt())
            CircadianWindow.AFTERNOON_CRUISE ->
                DrivePick(MoodPreset.GOLD_2000S, "2000s Classics", "00s", 0xFFB45309.toInt(), 0xFFEAB308.toInt())
            CircadianWindow.EVENING_SURGE ->
                DrivePick(MoodPreset.ENERGETIC, "All-Lang Power", "⚡", 0xFFDC2626.toInt(), 0xFFF97316.toInt())
            CircadianWindow.TWILIGHT_UNPLUGGED ->
                DrivePick(MoodPreset.MONSOON_DRIVE, "Long Drive", "🛣", 0xFF0F766E.toInt(), 0xFF3B82F6.toInt())
            CircadianWindow.SLEEP_SANCTUARY ->
                DrivePick(MoodPreset.UNPLUGGED, "Night Cruise", "AC", 0xFF0D9488.toInt(), 0xFF10B981.toInt())
        }
    }

    private fun buildBrowsableTab(mediaId: String, title: String, iconRes: Int): MediaBrowserCompat.MediaItem {
        val iconUri = Uri.parse("android.resource://$packageName/$iconRes")
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId(mediaId)
            .setTitle(title)
            .setIconUri(iconUri)
            .build()
        return MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_BROWSABLE)
    }

    private fun buildPlayableItem(
        mediaId: String,
        title: String,
        subtitle: String,
        monogram: String,
        accentColor: Int,
        secondaryColor: Int
    ): MediaBrowserCompat.MediaItem {
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId(mediaId)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIconBitmap(getEditorialTileBitmap(mediaId, monogram, accentColor, secondaryColor))
            .build()
        return MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
    }

    /**
     * BeatWall v27.3 — Chroma-Boosted Vibrant Artwork for Android Auto Coolwalk.
     * Android Auto derives its full-screen Now Playing blurred backdrop directly from METADATA_KEY_ALBUM_ART.
     * Boosting chromatic saturation (+22%) & framing with a rich album-palette luminous border makes the entire
     * car infotainment screen glow with vibrant color—even on darker Bollywood/Indie covers!
     */
    private fun getVibrantNowPlayingArt(state: ActiveTrackState): Bitmap {
        val rawCover = state.processedArt?.coverArt?.takeIf { !it.isRecycled }
        if (rawCover == null) {
            return getMoodCoverBitmap(
                "fallback_${activeMoodMonogram}_${activeMoodColorA}_${activeMoodColorB}",
                activeMoodMonogram,
                activeMoodColorA,
                activeMoodColorB
            )
        }
        val key = "${state.trackKey}_${rawCover.generationId}"
        cachedAutoArtBmp?.let { existing ->
            if (cachedAutoArtKey == key && !existing.isRecycled) return existing
        }

        val size = 512
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val glowA = boostChromaColor(state.processedArt.primaryGlowColor, 0.78f, 0.46f)
        val glowB = boostChromaColor(state.processedArt.lyricAccentColor, 0.84f, 0.54f)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                glowA, glowB, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

        // Chroma-boosted crisp cover inset by 8px so Coolwalk edge-sampling picks up luminous color
        val inset = 8
        val dst = Rect(inset, inset, size - inset, size - inset)
        val cm = ColorMatrix().apply { setSaturation(1.22f) }
        val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(rawCover, null, dst, artPaint)

        // Subtle luminous rim glow along perimeter
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6f
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                (glowB and 0x00FFFFFF) or 0xCC000000.toInt(),
                (glowA and 0x00FFFFFF) or 0xCC000000.toInt(),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(3f, 3f, size - 3f, size - 3f, rimPaint)

        cachedAutoArtBmp?.let { old ->
            try { if (!old.isRecycled) old.recycle() } catch (_: Throwable) {}
        }
        cachedAutoArtKey = key
        cachedAutoArtBmp = out
        return out
    }

    private fun boostChromaColor(color: Int, minSat: Float, targetLightness: Float): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[1] = hsl[1].coerceAtLeast(minSat).coerceAtMost(0.96f)
        hsl[2] = ((hsl[2] + targetLightness) * 0.5f).coerceIn(0.36f, 0.58f)
        return ColorUtils.HSLToColor(hsl)
    }

    /** Full-bleed vibrant jewel-toned mood artwork used during buffering/idle so Android Auto NEVER shows flat gray. */
    private fun getMoodCoverBitmap(key: String, monogram: String, colorA: Int, colorB: Int): Bitmap {
        return getEditorialTileBitmap(key, monogram, colorA, colorB)
    }

    /** BeatWall v27.3 — Full-bleed jewel-toned colorful gradient card (vivid like Spotify's curated hubs!). */
    private fun getEditorialTileBitmap(key: String, monogram: String, colorA: Int, colorB: Int): Bitmap {
        iconCache[key]?.let { if (!it.isRecycled) return it }
        val size = 320
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size * 0.5f
        val cy = size * 0.5f

        // Full-bleed rich diagonal dual-tone jewel gradient
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                colorA, colorB,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

        // Luminous top-left specular bloom for depth & glass richness
        val bloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                size * 0.22f, size * 0.20f, size * 0.72f,
                0x52FFFFFF, Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bloomPaint)

        // Subtle deep-shadow bottom-right anchor for crisp white monogram contrast
        val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                size * 0.85f, size * 0.88f, size * 0.78f,
                0x58000000, Color.TRANSPARENT, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), shadePaint)

        // Crisp translucent white glass ring
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5.5f
            color = 0x99FFFFFF.toInt()
        }
        canvas.drawCircle(cx, cy, size * 0.31f, ringPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setShadowLayer(12f, 0f, 4f, 0x66000000)
            textSize = when {
                monogram.length >= 3 -> 68f
                monogram.length == 2 -> 80f
                else -> 104f
            }
        }
        val fm = textPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(monogram, cx, baseline, textPaint)

        iconCache[key] = bmp
        return bmp
    }

    private data class DrivePick(
        val preset: MoodPreset,
        val subtitle: String,
        val monogram: String,
        val accentColor: Int,
        val secondaryColor: Int
    )

    private data class MoodCardSpec(
        val preset: MoodPreset,
        val subtitle: String,
        val monogram: String,
        val accentColor: Int,
        val secondaryColor: Int
    )

    companion object {
        private const val ROOT_ID = "beatwall_root"
        private const val TAB_DRIVE = "tab_drive"
        private const val TAB_MOODS = "tab_moods"
        private const val PREFIX_MOOD = "play:"
        private const val ACTION_RADIO = "action:radio"
        private const val ACTION_LOVE = "action:love"
        private const val CUSTOM_ACTION_LOVE = "com.beatwall.lyrics.AUTO_LOVE"
        private const val CUSTOM_ACTION_RADIO = "com.beatwall.lyrics.AUTO_RADIO"
        private const val CUSTOM_ACTION_DISLIKE = "com.beatwall.lyrics.AUTO_DISLIKE"

        private const val CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        private const val CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        private const val CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        private const val CONTENT_STYLE_GRID_ITEM_HINT_VALUE = 2
        private const val BROWSER_SERVICE_EXTRAS_KEY_SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"

        private val MOOD_CARDS = listOf(
            MoodCardSpec(MoodPreset.ENERGETIC, "Hindi · Eng · South", "⚡", 0xFFDC2626.toInt(), 0xFFF97316.toInt()),
            MoodCardSpec(MoodPreset.SHAKTI_TANDAV, "Rudra · Agam · Power", "🔱", 0xFFB91C1C.toInt(), 0xFFF59E0B.toInt()),
            MoodCardSpec(MoodPreset.SACRED, "Prabhati · Temple", "ॐ", 0xFFD97706.toInt(), 0xFFFBBF24.toInt()),
            MoodCardSpec(MoodPreset.ODIA, "Odia Albums & Hits", "ଓ", 0xFF0284C7.toInt(), 0xFF06B6D4.toInt()),
            MoodCardSpec(MoodPreset.SAMBALPURI, "Western Odisha", "SM", 0xFFDB2777.toInt(), 0xFFF43F5E.toInt()),
            MoodCardSpec(MoodPreset.HINDI, "Bollywood Melodies", "हिं", 0xFFEA580C.toInt(), 0xFFF59E0B.toInt()),
            MoodCardSpec(MoodPreset.GOLD_2000S, "2000s–2010s Gold", "00s", 0xFFB45309.toInt(), 0xFFEAB308.toInt()),
            MoodCardSpec(MoodPreset.ENGLISH, "Global Pop & Rock", "EN", 0xFF1D4ED8.toInt(), 0xFF0EA5E9.toInt()),
            MoodCardSpec(MoodPreset.SOUTH_FOLK, "Telugu & Tamil", "SF", 0xFFE11D48.toInt(), 0xFFF97316.toInt()),
            MoodCardSpec(MoodPreset.DJ_EDM, "Club & Bass Drops", "DJ", 0xFF7C3AED.toInt(), 0xFFEC4899.toInt()),
            MoodCardSpec(MoodPreset.MONSOON_DRIVE, "Rain & Highway", "🛣", 0xFF0F766E.toInt(), 0xFF3B82F6.toInt()),
            MoodCardSpec(MoodPreset.MASHUPS, "2010s Bollywood Mixes", "🎛", 0xFFEA580C.toInt(), 0xFFF43F5E.toInt()),
            MoodCardSpec(MoodPreset.UNPLUGGED, "Acoustic & Live", "AC", 0xFF0D9488.toInt(), 0xFF10B981.toInt()),
            MoodCardSpec(MoodPreset.CLASSICAL, "Ragas & Masters", "♪", 0xFF4F46E5.toInt(), 0xFFA855F7.toInt()),
            MoodCardSpec(MoodPreset.SOOTHING, "Night Calm & Sleep", "☾", 0xFF312E81.toInt(), 0xFF6366F1.toInt())
        )
    }
}
