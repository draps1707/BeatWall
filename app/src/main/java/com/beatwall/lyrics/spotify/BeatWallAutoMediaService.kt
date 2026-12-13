package com.beatwall.lyrics.spotify

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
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
import com.beatwall.lyrics.MediaSessionTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * BeatWall v26.1 — Android Auto Drive Edition
 *
 * 2-tab driving-safe MediaBrowserService for Android Auto:
 *  - Tab 1 (Drive): 4 big zero-scroll tiles — Auto-Pilot, More Like This, Love Track, and Clock-Smart Now Pick.
 *  - Tab 2 (Moods): All 12 MoodDial presets in a clean grid.
 *  - Hands-free Gemini / Google Assistant voice search ("Play Sambalpuri on BeatWall", etc.).
 */
class BeatWallAutoMediaService : MediaBrowserServiceCompat() {

    private lateinit var mediaSession: MediaSessionCompat
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val iconCache = ConcurrentHashMap<String, Bitmap>()

    override fun onCreate() {
        super.onCreate()
        mediaSession = MediaSessionCompat(this, "BeatWallAutoSession").apply {
            setCallback(sessionCallback)
            setPlaybackState(buildPlaybackState(PlaybackStateCompat.STATE_PAUSED, null))
            setMetadata(
                MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, "BeatWall MoodDial")
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "Tap Auto-Pilot to drive")
                    .build()
            )
            isActive = true
        }
        sessionToken = mediaSession.sessionToken
    }

    override fun onDestroy() {
        serviceScope.cancel()
        mediaSession.isActive = false
        mediaSession.release()
        for (bmp in iconCache.values) {
            try { if (!bmp.isRecycled) bmp.recycle() } catch (_: Throwable) {}
        }
        iconCache.clear()
        super.onDestroy()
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
                items.add(buildBrowsableTab(TAB_DRIVE, "Drive", "Auto-Pilot & quick actions", "▶", 0xFF10B981.toInt(), 0xFF064E3B.toInt()))
                items.add(buildBrowsableTab(TAB_MOODS, "Moods", "All 12 MoodDial genres", "♫", 0xFF6366F1.toInt(), 0xFF1E1B4B.toInt()))
            }
            TAB_DRIVE -> {
                val window = MoodDialMatrix.detectLiveWindow(applicationContext)
                items.add(
                    buildPlayableItem(
                        mediaId = "$PREFIX_MOOD${MoodPreset.AUTO_PILOT.id}",
                        title = "Auto-Pilot",
                        subtitle = "Drive Mix · ${window.label}",
                        glyph = "▶",
                        accentTop = 0xFF22C55E.toInt(),
                        accentBottom = 0xFF064E3B.toInt()
                    )
                )
                items.add(
                    buildPlayableItem(
                        mediaId = ACTION_RADIO,
                        title = "More Like This",
                        subtitle = "24 fresh tracks like now playing",
                        glyph = "∞",
                        accentTop = 0xFF38BDF8.toInt(),
                        accentBottom = 0xFF0C4A6E.toInt()
                    )
                )
                items.add(
                    buildPlayableItem(
                        mediaId = ACTION_LOVE,
                        title = "Love Track",
                        subtitle = "Heart song & boost Taste DNA",
                        glyph = "♥",
                        accentTop = 0xFFFB7185.toInt(),
                        accentBottom = 0xFF881337.toInt()
                    )
                )
                val (nowPreset, nowSub, nowGlyph, nowTop, nowBot) = pickSmartDriveMood(window)
                items.add(
                    buildPlayableItem(
                        mediaId = "$PREFIX_MOOD${nowPreset.id}",
                        title = "Now: ${nowPreset.shortLabel}",
                        subtitle = nowSub,
                        glyph = nowGlyph,
                        accentTop = nowTop,
                        accentBottom = nowBot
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
                            glyph = entry.glyph,
                            accentTop = entry.topColor,
                            accentBottom = entry.bottomColor
                        )
                    )
                }
            }
        }
        result.sendResult(items)
    }

    private val sessionCallback = object : MediaSessionCompat.Callback() {
        override fun onPlay() {
            triggerDriveMood(MoodPreset.AUTO_PILOT)
        }

        override fun onPause() {
            MediaSessionTracker.getInstance(applicationContext).togglePlayPause()
        }

        override fun onSkipToNext() {
            MediaSessionTracker.getInstance(applicationContext).skipToNext()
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
        updateSessionStatus("Saving to Taste DNA...", "BeatWall Drive", PlaybackStateCompat.STATE_BUFFERING)

        serviceScope.launch {
            val res = SpotifyMoodEngine.loveCurrentTrack(appCtx)
            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            finishAutoAction("Love Track", res)
        }
    }

    private fun triggerDriveSearch(query: String) {
        val appCtx = applicationContext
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
        mainHandler.post {
            val state = if (res.success) PlaybackStateCompat.STATE_PAUSED else PlaybackStateCompat.STATE_ERROR
            val errMsg = if (res.success) null else res.message
            updateSessionStatus(title, res.message, state, errMsg)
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
            mediaSession.setPlaybackState(buildPlaybackState(state, errorMessage))
        }
    }

    private fun buildPlaybackState(state: Int, errorMessage: String?): PlaybackStateCompat {
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or
            PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH
        val builder = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1.0f)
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
                DrivePick(MoodPreset.SACRED, "Morning Devotional", "ॐ", 0xFFF59E0B.toInt(), 0xFF78350F.toInt())
            CircadianWindow.AFTERNOON_CRUISE ->
                DrivePick(MoodPreset.GOLD_2000S, "Afternoon Nostalgia", "00s", 0xFFEAB308.toInt(), 0xFF713F12.toInt())
            CircadianWindow.EVENING_SURGE ->
                DrivePick(MoodPreset.SAMBALPURI, "Evening Drive Energy", "🥁", 0xFFEC4899.toInt(), 0xFF831843.toInt())
            CircadianWindow.TWILIGHT_UNPLUGGED ->
                DrivePick(MoodPreset.SOUTH_FOLK, "High-Energy Drive", "⚡", 0xFFF97316.toInt(), 0xFF7C2D12.toInt())
            CircadianWindow.SLEEP_SANCTUARY ->
                DrivePick(MoodPreset.SOOTHING, "Late-Night Calm Drive", "☾", 0xFF818CF8.toInt(), 0xFF1E1B4B.toInt())
        }
    }

    private fun buildBrowsableTab(
        mediaId: String,
        title: String,
        subtitle: String,
        glyph: String,
        topColor: Int,
        bottomColor: Int
    ): MediaBrowserCompat.MediaItem {
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId(mediaId)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIconBitmap(getTileBadge(mediaId, glyph, topColor, bottomColor))
            .build()
        return MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_BROWSABLE)
    }

    private fun buildPlayableItem(
        mediaId: String,
        title: String,
        subtitle: String,
        glyph: String,
        accentTop: Int,
        accentBottom: Int
    ): MediaBrowserCompat.MediaItem {
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId(mediaId)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIconBitmap(getTileBadge(mediaId, glyph, accentTop, accentBottom))
            .build()
        return MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
    }

    private fun getTileBadge(key: String, glyph: String, topColor: Int, bottomColor: Int): Bitmap {
        iconCache[key]?.let { if (!it.isRecycled) return it }
        val size = 192
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), topColor, bottomColor, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(RectF(8f, 8f, size - 8f, size - 8f), 36f, 36f, bgPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = 0x55FFFFFF.toInt()
        }
        canvas.drawRoundRect(RectF(9.5f, 9.5f, size - 9.5f, size - 9.5f), 35f, 35f, borderPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = if (glyph.length >= 3) 56f else 78f
        }
        val fm = textPaint.fontMetrics
        val baseline = size * 0.5f - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(glyph, size * 0.5f, baseline, textPaint)
        iconCache[key] = bmp
        return bmp
    }

    private data class DrivePick(
        val preset: MoodPreset,
        val subtitle: String,
        val glyph: String,
        val topColor: Int,
        val bottomColor: Int
    )

    private data class MoodCardSpec(
        val preset: MoodPreset,
        val subtitle: String,
        val glyph: String,
        val topColor: Int,
        val bottomColor: Int
    )

    companion object {
        private const val ROOT_ID = "beatwall_root"
        private const val TAB_DRIVE = "tab_drive"
        private const val TAB_MOODS = "tab_moods"
        private const val PREFIX_MOOD = "play:"
        private const val ACTION_RADIO = "action:radio"
        private const val ACTION_LOVE = "action:love"

        private const val CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        private const val CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        private const val CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        private const val CONTENT_STYLE_GRID_ITEM_HINT_VALUE = 2
        private const val BROWSER_SERVICE_EXTRAS_KEY_SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"

        private val MOOD_CARDS = listOf(
            MoodCardSpec(MoodPreset.ENERGETIC, "High-energy drive anthems", "⚡", 0xFFEF4444.toInt(), 0xFF7F1D1D.toInt()),
            MoodCardSpec(MoodPreset.DJ_EDM, "Club & highway drops", "🎧", 0xFFA855F7.toInt(), 0xFF4C1D95.toInt()),
            MoodCardSpec(MoodPreset.UNPLUGGED, "Acoustic & Coke Studio", "🎸", 0xFF14B8A6.toInt(), 0xFF134E4A.toInt()),
            MoodCardSpec(MoodPreset.HINDI, "Modern & classic Bollywood", "हिं", 0xFFF97316.toInt(), 0xFF7C2D12.toInt()),
            MoodCardSpec(MoodPreset.ODIA, "Odia albums & Human Sagar", "ଓ", 0xFF06B6D4.toInt(), 0xFF164E63.toInt()),
            MoodCardSpec(MoodPreset.SAMBALPURI, "Western Odisha bangers", "🥁", 0xFFEC4899.toInt(), 0xFF831843.toInt()),
            MoodCardSpec(MoodPreset.SOUTH_FOLK, "Telugu & Tamil mass + folk", "🔥", 0xFFF43F5E.toInt(), 0xFF881337.toInt()),
            MoodCardSpec(MoodPreset.ENGLISH, "Pop, rock & Kota classics", "EN", 0xFF3B82F6.toInt(), 0xFF1E3A8A.toInt()),
            MoodCardSpec(MoodPreset.GOLD_2000S, "2000s–2010s golden era", "00s", 0xFFEAB308.toInt(), 0xFF713F12.toInt()),
            MoodCardSpec(MoodPreset.SACRED, "Odia, Hindi & Sanskrit bhakti", "ॐ", 0xFFF59E0B.toInt(), 0xFF78350F.toInt()),
            MoodCardSpec(MoodPreset.CLASSICAL, "Ragas, sitar & bansuri", "♪", 0xFF8B5CF6.toInt(), 0xFF3B0764.toInt()),
            MoodCardSpec(MoodPreset.SOOTHING, "Calm, lofi & night cruise", "☾", 0xFF6366F1.toInt(), 0xFF1E1B4B.toInt())
        )
    }
}
