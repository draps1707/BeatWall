package com.beatwall.lyrics.spotify

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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

    override fun onCreate() {
        super.onCreate()
        tracker = MediaSessionTracker.getInstance(applicationContext)
        mediaSession = MediaSessionCompat(this, "BeatWallAutoSession").apply {
            setCallback(sessionCallback)
            setPlaybackState(buildPlaybackState(PlaybackStateCompat.STATE_PAUSED, 0L, null))
            setMetadata(
                MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, "BeatWall MoodDial")
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "Tap Auto-Pilot to drive")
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
        tracker.removeListener(this)
        serviceScope.cancel()
        mediaSession.isActive = false
        mediaSession.release()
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
            val metaBuilder = MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, state.title.ifBlank { "BeatWall MoodDial" })
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, state.artist.ifBlank { "BeatWall Drive" })
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, state.durationMs.coerceAtLeast(0L))
            val artBmp = state.processedArt?.coverArt?.takeIf { !it.isRecycled }
            if (artBmp != null) {
                metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artBmp)
            }
            mediaSession.setMetadata(metaBuilder.build())
            val pbState = if (state.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
            mediaSession.setPlaybackState(buildPlaybackState(pbState, state.currentPositionMs(), null))
        }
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
                        accentColor = 0xFF22C55E.toInt()
                    )
                )
                items.add(
                    buildPlayableItem(
                        mediaId = ACTION_RADIO,
                        title = "More Like This",
                        subtitle = "24 Similar Tracks",
                        monogram = "∞",
                        accentColor = 0xFF38BDF8.toInt()
                    )
                )
                val (nowPreset, nowSub, nowMono, nowAccent) = pickSmartDriveMood(window)
                items.add(
                    buildPlayableItem(
                        mediaId = "$PREFIX_MOOD${nowPreset.id}",
                        title = "Now: ${nowPreset.shortLabel}",
                        subtitle = nowSub,
                        monogram = nowMono,
                        accentColor = nowAccent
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
                            accentColor = entry.accentColor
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
            tracker.togglePlayPause()
        }

        override fun onSkipToNext() {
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
            serviceScope.launch {
                val ok = SpotifyMoodEngine.playQueueTrackAt(applicationContext, idx)
                if (!ok) {
                    mainHandler.post {
                        Toast.makeText(applicationContext, "Could not jump to track", Toast.LENGTH_SHORT).show()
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
        isRollingCommand = true
        SpotifyPrefsStore.setAudioRouteContext(appCtx, "CAR")
        SpotifyPrefsStore.setActiveMoodId(appCtx, preset.id)
        updateSessionStatus("Rolling ${preset.shortLabel}...", "BeatWall Drive", PlaybackStateCompat.STATE_BUFFERING)

        serviceScope.launch {
            val res = SpotifyMoodEngine.triggerMood(appCtx, preset)
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            finishAutoAction(preset.shortLabel, res)
        }
    }

    private fun triggerDriveRadio() {
        val appCtx = applicationContext
        isRollingCommand = true
        SpotifyPrefsStore.setAudioRouteContext(appCtx, "CAR")
        updateSessionStatus("Seeding Radio ∞...", "BeatWall Drive", PlaybackStateCompat.STATE_BUFFERING)

        serviceScope.launch {
            val res = SpotifyMoodEngine.triggerMoreLikeThis(appCtx)
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            finishAutoAction("More Like This", res)
        }
    }

    private fun triggerDriveLove() {
        val appCtx = applicationContext
        serviceScope.launch {
            val res = SpotifyMoodEngine.loveCurrentTrack(appCtx)
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            mainHandler.post {
                Toast.makeText(appCtx, res.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun triggerDriveDislike() {
        val appCtx = applicationContext
        serviceScope.launch {
            val res = SpotifyMoodEngine.dislikeCurrentTrack(appCtx)
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            mainHandler.post {
                Toast.makeText(appCtx, res.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun triggerDriveSearch(query: String) {
        val appCtx = applicationContext
        isRollingCommand = true
        SpotifyPrefsStore.setAudioRouteContext(appCtx, "CAR")
        SpotifyPrefsStore.recordRecentSearch(appCtx, query)
        updateSessionStatus("Searching '$query'...", "BeatWall Drive", PlaybackStateCompat.STATE_BUFFERING)

        serviceScope.launch {
            val res = SpotifyMoodEngine.triggerCustomSearch(appCtx, query)
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            finishAutoAction(query, res)
        }
    }

    private fun finishAutoAction(title: String, res: MoodLaunchResult) {
        isRollingCommand = false
        mainHandler.post {
            if (res.success) {
                val live = tracker.getCurrentState()
                if (live != null && live.title.isNotBlank()) {
                    mirrorTrackState(live)
                } else {
                    updateSessionStatus(title, res.message, PlaybackStateCompat.STATE_PLAYING)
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
            mediaSession.setMetadata(
                MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle)
                    .build()
            )
            mediaSession.setPlaybackState(buildPlaybackState(state, 0L, errorMessage))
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
                    "Love Track",
                    R.drawable.ic_auto_love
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
            "auto" in low || "drive" in low || "pilot" in low -> MoodPreset.AUTO_PILOT
            "sambalpuri" in low || "rangabati" in low -> MoodPreset.SAMBALPURI
            "south" in low || "telugu" in low || "tamil" in low -> MoodPreset.SOUTH_FOLK
            "2000" in low || "gold" in low || "nostalgia" in low -> MoodPreset.GOLD_2000S
            "odia" in low || "oriya" in low -> MoodPreset.ODIA
            "sacred" in low || "bhajan" in low || "devotional" in low -> MoodPreset.SACRED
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
            CircadianWindow.DAWN_WAKEUP, CircadianWindow.MORNING_FOCUS ->
                DrivePick(MoodPreset.SACRED, "Morning Bhakti", "ॐ", 0xFFF59E0B.toInt())
            CircadianWindow.AFTERNOON_CRUISE ->
                DrivePick(MoodPreset.GOLD_2000S, "2000s Classics", "00s", 0xFFEAB308.toInt())
            CircadianWindow.EVENING_SURGE ->
                DrivePick(MoodPreset.SAMBALPURI, "Evening Hits", "SM", 0xFFEC4899.toInt())
            CircadianWindow.TWILIGHT_UNPLUGGED ->
                DrivePick(MoodPreset.SOUTH_FOLK, "Mass & Folk", "SF", 0xFFF97316.toInt())
            CircadianWindow.SLEEP_SANCTUARY ->
                DrivePick(MoodPreset.SOOTHING, "Night Calm", "☾", 0xFF818CF8.toInt())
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
        accentColor: Int
    ): MediaBrowserCompat.MediaItem {
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId(mediaId)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIconBitmap(getEditorialTileBitmap(mediaId, monogram, accentColor))
            .build()
        return MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
    }

    /** Dark-glass obsidian editorial tile with subtle colored aura & glowing ring (matches BeatWall luxury OLED look). */
    private fun getEditorialTileBitmap(key: String, monogram: String, accentColor: Int): Bitmap {
        iconCache[key]?.let { if (!it.isRecycled) return it }
        val size = 256
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size * 0.5f
        val cy = size * 0.5f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                0xFF0D111C.toInt(), 0xFF171E2E.toInt(),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(RectF(6f, 6f, size - 6f, size - 6f), 42f, 42f, bgPaint)

        val glowColor = (accentColor and 0x00FFFFFF) or 0x55000000
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx, cy, size * 0.44f, glowColor, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(cx, cy, size * 0.44f, glowPaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
            color = (accentColor and 0x00FFFFFF) or 0xAA000000.toInt()
        }
        canvas.drawCircle(cx, cy, size * 0.30f, ringPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textSize = when {
                monogram.length >= 3 -> 54f
                monogram.length == 2 -> 64f
                else -> 82f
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
        val accentColor: Int
    )

    private data class MoodCardSpec(
        val preset: MoodPreset,
        val subtitle: String,
        val monogram: String,
        val accentColor: Int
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
            MoodCardSpec(MoodPreset.ENERGETIC, "High-BPM Anthems", "HI", 0xFFEF4444.toInt()),
            MoodCardSpec(MoodPreset.DJ_EDM, "Club & Drops", "DJ", 0xFFA855F7.toInt()),
            MoodCardSpec(MoodPreset.UNPLUGGED, "Acoustic & Live", "AC", 0xFF14B8A6.toInt()),
            MoodCardSpec(MoodPreset.HINDI, "Bollywood Hits", "हिं", 0xFFF97316.toInt()),
            MoodCardSpec(MoodPreset.ODIA, "Odia Classics", "ଓ", 0xFF06B6D4.toInt()),
            MoodCardSpec(MoodPreset.SAMBALPURI, "Western Odisha", "SM", 0xFFEC4899.toInt()),
            MoodCardSpec(MoodPreset.SOUTH_FOLK, "Telugu & Tamil", "SF", 0xFFF43F5E.toInt()),
            MoodCardSpec(MoodPreset.ENGLISH, "Global Pop & Rock", "EN", 0xFF3B82F6.toInt()),
            MoodCardSpec(MoodPreset.GOLD_2000S, "2000s–2010s Gold", "00s", 0xFFEAB308.toInt()),
            MoodCardSpec(MoodPreset.SACRED, "Devotional", "ॐ", 0xFFF59E0B.toInt()),
            MoodCardSpec(MoodPreset.CLASSICAL, "Ragas & Strings", "♪", 0xFF8B5CF6.toInt()),
            MoodCardSpec(MoodPreset.SOOTHING, "Calm & Night", "☾", 0xFF6366F1.toInt())
        )
    }
}
