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
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.os.Bundle
import android.os.SystemClock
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
import kotlinx.coroutines.delay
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
    @Volatile private var lastMirroredMetaSig: String = ""
    @Volatile private var isRollingCommand = false
    @Volatile private var activeCommandJob: Job? = null
    @Volatile private var androidAutoConnected: Boolean = false
    @Volatile private var userPausedAtMs: Long = 0L
    @Volatile private var lastMirroredWasPlaying: Boolean = false
    @Volatile private var wasPlayingBeforeLastPause: Boolean = false
    @Volatile private var assistantAudioActive: Boolean = false
    @Volatile private var assistantAudioStartedAtMs: Long = 0L
    @Volatile private var lastRealAssistantReplyEndedAtMs: Long = 0L
    @Volatile private var assistantMicRecording: Boolean = false
    @Volatile private var playbackCallbackRegistered: Boolean = false
    @Volatile private var recordingCallbackRegistered: Boolean = false
    @Volatile private var assistantResumeJob: Job? = null
    @Volatile private var autoConnectJob: Job? = null
    @Volatile private var pendingWakeHandoffJob: Job? = null
    private val commandSeq = AtomicLong(0L)
    private var currentTrackLoved = false
    private var lastMirroredTrackKey = ""
    @Volatile private var lastNotifiedDriveSlot: String = ""
    @Volatile private var activeMoodPillLabel: String = ""
    @Volatile private var activeMoodPillSetAtMs: Long = 0L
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
        DriveDiagnosticsLog.installCrashHandler(applicationContext)
        tracker = MediaSessionTracker.getInstance(applicationContext)
        mediaSession = MediaSessionCompat(this, "BeatWallAutoSession").apply {
            setCallback(sessionCallback)
            setPlaybackState(buildPlaybackState(PlaybackStateCompat.STATE_PAUSED, 0L, null))
            val bootArt = getMoodCoverBitmap("boot_auto_pilot", "▶", activeMoodColorA, activeMoodColorB)
            setMetadata(
                MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, "BeatWall MoodDial")
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "Tap BeatFlow to drive")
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

    override fun onUnbind(intent: Intent?): Boolean {
        if (androidAutoConnected || isAndroidAutoConnectedNow) {
            DriveDiagnosticsLog.record(applicationContext, "AA_UNBIND", "Service unbound (wasConnected=$androidAutoConnected)", flushNow = true)
        }
        androidAutoConnected = false
        isAndroidAutoConnectedNow = false
        SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(applicationContext)
        assistantAudioActive = false
        assistantResumeJob?.cancel()
        autoConnectJob?.cancel()
        unregisterAssistantPlaybackCallback()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        SpotifyMoodEngine.onActiveQueueChanged = null
        mainHandler.removeCallbacks(clearTransientStatusRunnable)
        mainHandler.removeCallbacks(playbackWatchdogRunnable)
        DriveDiagnosticsLog.record(applicationContext, "AA_DESTROY", "Service destroyed (wasConnected=$androidAutoConnected)", flushNow = true)
        unregisterAssistantPlaybackCallback()
        androidAutoConnected = false
        isAndroidAutoConnectedNow = false
        SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(applicationContext)
        lastMirroredWasPlaying = false
        wasPlayingBeforeLastPause = false
        assistantAudioActive = false
        assistantAudioStartedAtMs = 0L
        lastRealAssistantReplyEndedAtMs = 0L
        assistantMicRecording = false
        assistantResumeJob?.cancel()
        autoConnectJob?.cancel()
        tracker.removeListener(this)
        serviceScope.cancel()
        mediaSession.isActive = false
        mediaSession.release()
        // BeatWall v31.2.6: Never call .recycle() on Bitmaps handed to MediaDescriptionCompat /
        // MediaSessionCompat — Android Auto may still parcel them across Binder IPC.
        // Clearing references lets Android's NativeAllocationRegistry/GC reclaim them safely.
        cachedAutoArtBmp = null
        cachedAutoArtKey = ""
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
                val (qTitle, qItems) = SpotifyMoodEngine.getActiveQueueSnapshot(applicationContext)
                if (qItems.isNotEmpty()) {
                    pushQueueToSession(qTitle, qItems, currentTitle = state.title)
                }
                currentTrackLoved = state.title.isNotBlank() &&
                    SpotifyPrefsStore.isTrackLoved(applicationContext, state.title, state.artist)
                if (transientStatusTrackKey.isNotEmpty() && transientStatusTrackKey != trackKey) {
                    mainHandler.removeCallbacks(clearTransientStatusRunnable)
                    transientStatusText = null
                    transientStatusTrackKey = ""
                }
            }
            val nowElapsed = System.currentTimeMillis()
            val prevWasPlaying = lastMirroredWasPlaying
            lastMirroredWasPlaying = state.isPlaying
            if (state.isPlaying != prevWasPlaying) {
                DriveDiagnosticsLog.record(
                    applicationContext,
                    "PB_FLIP",
                    "${if (prevWasPlaying) "PLAY" else "PAUSE"}->${if (state.isPlaying) "PLAY" else "PAUSE"} title='${state.title.take(36)}' pos=${state.currentPositionMs()}ms car=${isActuallyInCarMode()} aa=$androidAutoConnected"
                )
            }
            if (state.isPlaying) {
                wasPlayingBeforeLastPause = false
                val activeSlotName = MoodDialMatrix.detectMicroSlot(applicationContext).name
                SpotifyPrefsStore.recordLastPlayingSlot(applicationContext, activeSlotName)
                if (activeSlotName != lastNotifiedDriveSlot) {
                    lastNotifiedDriveSlot = activeSlotName
                    try { notifyChildrenChanged(TAB_DRIVE) } catch (_: Throwable) {}
                }
                assistantResumeJob?.cancel()
                assistantResumeJob = null
                mainHandler.removeCallbacks(playbackWatchdogRunnable)
                // v31.9.2 Wake-On-First-Play Handoff: if cold Spotify woke 1-2s after SKIP_4_BG
                // and resumed a stale track from a prior drive, immediately hand off to the fresh BeatWall playlist.
                if (!prevWasPlaying &&
                    !isRollingCommand &&
                    (androidAutoConnected || isActuallyInCarMode()) &&
                    !isPhoneCallActive() &&
                    pendingWakeHandoffJob?.isActive != true &&
                    SpotifyMoodEngine.hasPendingBgWake(45_000L) &&
                    !SpotifyMoodEngine.isTrackInActiveQueue(applicationContext, state.title)
                ) {
                    val staleTitle = state.title.take(36)
                    val appCtx = applicationContext
                    pendingWakeHandoffJob = serviceScope.launch {
                        DriveDiagnosticsLog.record(
                            appCtx,
                            "AA_AUTOPLAY",
                            "Wake-on-first-play handoff from stale='$staleTitle'",
                            flushNow = true
                        )
                        SpotifyMoodEngine.completePendingBgWakeOnCarConnect(appCtx)
                    }
                }
            } else if (prevWasPlaying &&
                (androidAutoConnected || isActuallyInCarMode()) &&
                !isRollingCommand &&
                (nowElapsed - externalUserPausedAtMs) > 3_500L
            ) {
                wasPlayingBeforeLastPause = true
            }
            val artistClean = formatCompactArtist(state.artist)
            val displaySubtitle = transientStatusText ?: artistClean
            val albumLabel = resolveAlbumLabel(state.title)
            val artBmp = getVibrantNowPlayingArt(state)
            val metaSig = "$trackKey|$displaySubtitle|$albumLabel|${state.durationMs}|${System.identityHashCode(artBmp)}"
            if (metaSig != lastMirroredMetaSig) {
                lastMirroredMetaSig = metaSig
                val metaBuilder = MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, state.title.ifBlank { "BeatWall MoodDial" })
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, displaySubtitle)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, albumLabel)
                    .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, state.durationMs.coerceAtLeast(0L))
                    .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artBmp)
                mediaSession.setMetadata(metaBuilder.build())
            }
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

    @Volatile private var activeQueueItemId: Long = MediaSessionCompat.QueueItem.UNKNOWN_ID.toLong()

    private val queueSuffixDashRegex = Regex(
        """\s*[-–—]\s*(?:from\s+["'“”]?.*|remaster(?:ed)?.*|radio edit.*|single version.*|bonus track.*|live.*|acoustic.*|unplugged.*|lofi.*|slowed.*)""",
        RegexOption.IGNORE_CASE
    )
    private val queueSuffixParenRegex = Regex(
        """\s*[\(\[]\s*(?:from\s+.*|feat\.?.*|ft\.?.*|featuring.*|with\s+.*|remaster(?:ed)?.*|version.*|original.*)[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val queueNonAlnumRegex = Regex("""[^\p{L}\p{N}]+""")

    private fun normalizeTrackTitleForQueueMatch(raw: String): String {
        val stripped = raw.trim()
            .replace(queueSuffixDashRegex, "")
            .replace(queueSuffixParenRegex, "")
            .lowercase(Locale.US)
        return queueNonAlnumRegex.replace(stripped, " ").trim()
    }

    private fun isSameTrackForQueue(queueTitle: String, liveTitle: String): Boolean {
        val liveTrim = liveTitle.trim()
        if (liveTrim.isBlank()) return false
        val qTrim = queueTitle.trim()
        if (qTrim.equals(liveTrim, ignoreCase = true)) return true
        val normQ = normalizeTrackTitleForQueueMatch(qTrim)
        val normL = normalizeTrackTitleForQueueMatch(liveTrim)
        if (normQ.isBlank() || normL.isBlank()) return false
        if (normQ == normL) return true
        return normQ.length >= 5 && normL.length >= 5 &&
            (normQ.startsWith("$normL ") || normL.startsWith("$normQ "))
    }

    private fun pushQueueToSession(
        queueTitle: String,
        items: List<QueueTrackItem>,
        currentTitle: String? = null
    ) {
        val activeRaw = (currentTitle ?: tracker.getCurrentState()?.title).orEmpty().trim()
        val matchedIdx = if (activeRaw.isNotBlank()) {
            items.indexOfFirst { idxItem ->
                isSameTrackForQueue(idxItem.title, activeRaw)
            }
        } else -1
        activeQueueItemId = if (matchedIdx >= 0) {
            matchedIdx.toLong()
        } else {
            MediaSessionCompat.QueueItem.UNKNOWN_ID.toLong()
        }
        val hidePlayed = SpotifyPrefsStore.isHidePlayedQueueEnabled(applicationContext)
        val startIdx = if (hidePlayed && matchedIdx > 0) matchedIdx else 0
        val applyQueue = Runnable {
            try {
                val queueItems = ArrayList<MediaSessionCompat.QueueItem>((items.size - startIdx).coerceAtLeast(0))
                for (idx in startIdx until items.size) {
                    val item = items[idx]
                    val rawTitle = item.title.ifBlank { "Track ${idx + 1}" }
                    val isNow = idx == matchedIdx
                    val badgeText = if (isNow) "▶" else String.format(Locale.US, "%02d", idx + 1)
                    val displayTitle = if (isNow) "▶ $rawTitle" else rawTitle
                    val desc = MediaDescriptionCompat.Builder()
                        .setMediaId(item.uri)
                        .setTitle(displayTitle)
                        .setSubtitle(formatCompactArtist(item.artist))
                        .setIconBitmap(getQueueBadgeBitmap(badgeText, isNow))
                        .build()
                    queueItems.add(MediaSessionCompat.QueueItem(desc, idx.toLong()))
                }
                mediaSession.setQueueTitle(queueTitle)
                mediaSession.setQueue(queueItems)
            } catch (_: Throwable) {}
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyQueue.run()
        } else {
            mainHandler.post(applyQueue)
        }
    }

    private val artistSplitRegex = Regex(
        """\s*(?:,|;|&|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b)\s*""",
        RegexOption.IGNORE_CASE
    )

    private fun formatCompactArtist(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return "BeatWall Drive"
        val parts = trimmed
            .split(artistSplitRegex)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        if (parts.isEmpty()) return trimmed.take(30)
        val joined = parts.take(2).joinToString(" · ")
        return if (joined.length <= 32) joined else parts.first().take(30)
    }

    private fun getQueueBadgeBitmap(label: String, isActive: Boolean): Bitmap {
        val key = "qbadge_${label}_$isActive"
        iconCache[key]?.let { if (!it.isRecycled) return it }
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isActive) 0xFF059669.toInt() else 0xFF1E293B.toInt()
        }
        canvas.drawRoundRect(8f, 8f, size - 8f, size - 8f, 24f, 24f, bgPaint)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textSize = if (isActive) 56f else 48f
        }
        val fm = textPaint.fontMetrics
        val baseline = size * 0.5f - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(label, size * 0.5f, baseline, textPaint)
        if (iconCache.size >= 48) {
            val staleKey = iconCache.keys.firstOrNull { it.startsWith("qbadge_") && it != key }
            if (staleKey != null) iconCache.remove(staleKey)
        }
        iconCache[key] = bmp
        return bmp
    }

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?
    ): BrowserRoot {
        val pkgLower = clientPackageName.lowercase(Locale.US)
        val isTrustedAutoHost =
            pkgLower == "com.google.android.projection.gearhead" ||
                pkgLower == "com.google.android.googlequicksearchbox" ||
                pkgLower == "com.google.android.carassistant" ||
                pkgLower == "com.android.systemui" ||
                pkgLower.startsWith("com.google.android.apps.auto") ||
                pkgLower.startsWith("com.android.car") ||
                pkgLower.startsWith("android.car") ||
                clientUid == android.os.Process.SYSTEM_UID ||
                clientUid == android.os.Process.myUid() ||
                isActuallyInCarMode()
        if (isTrustedAutoHost) {
            val isProjectionHost =
                pkgLower == "com.google.android.projection.gearhead" ||
                    pkgLower.startsWith("com.google.android.apps.auto") ||
                    pkgLower.startsWith("com.android.car") ||
                    pkgLower.startsWith("android.car") ||
                    isActuallyInCarMode()
            if (isProjectionHost) {
                androidAutoConnected = true
                isAndroidAutoConnectedNow = true
                registerAssistantPlaybackCallback()
                SpotifyPrefsStore.setAudioRouteContext(applicationContext, "CAR")
                DriveDiagnosticsLog.record(applicationContext, "AA_CONNECT", "onGetRoot pkg=$clientPackageName carUi=${isActuallyInCarMode()}", flushNow = true)
                scheduleAutoPlayOnCarConnect()
            }
        }
        val extras = Bundle().apply {
            putBoolean(CONTENT_STYLE_SUPPORTED, true)
            putInt(CONTENT_STYLE_BROWSABLE_HINT, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(CONTENT_STYLE_PLAYABLE_HINT, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putBoolean(BROWSER_SERVICE_EXTRAS_KEY_SEARCH_SUPPORTED, true)
        }
        return BrowserRoot(ROOT_ID, extras)
    }

    private fun isActuallyInCarMode(): Boolean {
        val ui = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager ?: return false
        return try {
            ui.currentModeType == Configuration.UI_MODE_TYPE_CAR
        } catch (_: Throwable) {
            false
        }
    }

    private fun isPhoneCallActive(): Boolean {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            am.mode == AudioManager.MODE_IN_CALL ||
                am.mode == AudioManager.MODE_IN_COMMUNICATION ||
                am.mode == AudioManager.MODE_RINGTONE
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * BeatWall v30.4 — Smart Auto-Play when Android Auto connects (wired or wireless).
     * Waits 2.5s for car audio handshake, respects 10-min cooldown & phone calls,
     * resumes paused track first, else rolls Auto-Pilot (Morning Sacred or AI DJ Drive).
     */
    /**
     * BeatWall v31.1.6 — Event-driven, zero-limit Gemini / Voice / Call playback observer (ZERO requestAudioFocus!).
     * Never interrupts while user is speaking (even 60s+) and never fights manual Pause.
     * Fires the exact millisecond USAGE_ASSISTANT / USAGE_VOICE_COMMUNICATION audio starts & stops,
     * then cleanly resumes music 1.5s after Gemini finishes replying (even after a 2+ minute answer).
     */
    private fun hasActiveVoiceRecording(configs: List<AudioRecordingConfiguration>?): Boolean {
        val list = configs ?: return false
        return list.any { cfg ->
            try {
                // Ignore silenced captures and passive always-on hotword detector (source 1999).
                !cfg.isClientSilenced && cfg.clientAudioSource != 1999
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun isAssistantMicRecordingNow(): Boolean {
        if (assistantMicRecording) return true
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            hasActiveVoiceRecording(am.activeRecordingConfigurations)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * BeatWall v31.2.6 — Microphone recording observer for steering-wheel Assistant / Gemini.
     * Prevents BeatWall from resuming Spotify while the user is speaking into the car mic
     * after the 0.8s "ding / mic open" chime ends.
     */
    private val audioRecordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            if (!androidAutoConnected && !isActuallyInCarMode()) return
            val micNow = hasActiveVoiceRecording(configs)
            val prev = assistantMicRecording
            assistantMicRecording = micNow
            if (micNow && !prev) {
                assistantResumeJob?.cancel()
                assistantResumeJob = null
                DriveDiagnosticsLog.record(
                    applicationContext,
                    "ASSISTANT_MIC",
                    "Mic listening STARTED (wasPlaying=$wasPlayingBeforeLastPause)"
                )
            } else if (!micNow && prev) {
                DriveDiagnosticsLog.record(
                    applicationContext,
                    "ASSISTANT_MIC",
                    "Mic listening ENDED (wasPlaying=$wasPlayingBeforeLastPause assistantAudio=$assistantAudioActive)"
                )
                if (!assistantAudioActive &&
                    wasPlayingBeforeLastPause &&
                    SpotifyPrefsStore.isAndroidAutoReverseResumeEnabled(applicationContext) &&
                    !isRollingCommand
                ) {
                    // Give Gemini 4.0s to start its spoken TTS reply before assuming silent cancel.
                    schedulePostAssistantResume(delayMs = 4_000L)
                }
            }
        }
    }

    private val audioPlaybackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            if (!androidAutoConnected && !isActuallyInCarMode()) return
            val inPhoneCall = isPhoneCallActive()
            val list = configs ?: emptyList()
            val assistantNow = !inPhoneCall && list.any { cfg ->
                val u = cfg.audioAttributes.usage
                u == AudioAttributes.USAGE_ASSISTANT ||
                    u == AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY ||
                    u == AudioAttributes.USAGE_VOICE_COMMUNICATION
            }
            val prev = assistantAudioActive
            assistantAudioActive = assistantNow
            if (assistantNow && !prev) {
                assistantAudioStartedAtMs = SystemClock.elapsedRealtime()
                assistantResumeJob?.cancel()
                assistantResumeJob = null
                DriveDiagnosticsLog.record(
                    applicationContext,
                    "ASSISTANT_AUDIO",
                    "Gemini/Voice reply STARTED (wasPlaying=$wasPlayingBeforeLastPause mic=$assistantMicRecording)"
                )
            } else if (!assistantNow && prev) {
                val durMs = if (assistantAudioStartedAtMs > 0L) {
                    (SystemClock.elapsedRealtime() - assistantAudioStartedAtMs).coerceAtLeast(0L)
                } else 0L
                val nowElapsed = SystemClock.elapsedRealtime()
                val isShortChime = durMs in 1L..1_299L
                if (!isShortChime && durMs >= 1_300L) {
                    lastRealAssistantReplyEndedAtMs = nowElapsed
                }
                val isClosingChime = isShortChime &&
                    lastRealAssistantReplyEndedAtMs > 0L &&
                    (nowElapsed - lastRealAssistantReplyEndedAtMs) in 0L..5_000L
                val micNow = isAssistantMicRecordingNow()
                DriveDiagnosticsLog.record(
                    applicationContext,
                    "ASSISTANT_AUDIO",
                    "Gemini/Voice reply ENDED (dur=${durMs}ms chime=$isShortChime closing=$isClosingChime mic=$micNow wasPlaying=$wasPlayingBeforeLastPause)"
                )
                if (!micNow &&
                    wasPlayingBeforeLastPause &&
                    SpotifyPrefsStore.isAndroidAutoReverseResumeEnabled(applicationContext) &&
                    !isRollingCommand
                ) {
                    // BeatWall v31.7.2: Car head-unit mic isn't visible to phone AudioRecordingCallback.
                    // Give a full 20s after an opening chime so the driver can finish speaking & Gemini
                    // can think without Spotify cutting in; resume in 1.5s after a real reply or closing chime.
                    val resumeDelayMs = if (isShortChime && !isClosingChime) 20_000L else 1_500L
                    schedulePostAssistantResume(delayMs = resumeDelayMs)
                }
            }
        }
    }

    private fun registerAssistantPlaybackCallback() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (!playbackCallbackRegistered) {
            try {
                am.registerAudioPlaybackCallback(audioPlaybackCallback, mainHandler)
                playbackCallbackRegistered = true
            } catch (_: Throwable) {
            }
        }
        if (!recordingCallbackRegistered) {
            try {
                am.registerAudioRecordingCallback(audioRecordingCallback, mainHandler)
                recordingCallbackRegistered = true
            } catch (_: Throwable) {
            }
        }
    }

    private fun unregisterAssistantPlaybackCallback() {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (playbackCallbackRegistered) {
            playbackCallbackRegistered = false
            try {
                am.unregisterAudioPlaybackCallback(audioPlaybackCallback)
            } catch (_: Throwable) {
            }
        }
        if (recordingCallbackRegistered) {
            recordingCallbackRegistered = false
            try {
                am.unregisterAudioRecordingCallback(audioRecordingCallback)
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * BeatWall v31.1.4 — Unified Car Connect / onPlay Fresh-BeatFlow Rule:
     * Only resume an existing paused track if it was playing < 5 minutes ago in the SAME MicroSlot
     * (protects against a 10-sec Wireless AA hiccup or 2-min petrol stop) AND passes Morning Sacred Lock.
     * Any pause >= 5 min or different time slot ALWAYS rolls fresh BeatFlow!
     */
    private fun isSacredSafeForCurrentSlot(appCtx: Context, live: ActiveTrackState?): Boolean {
        val curSlot = MoodDialMatrix.detectMicroSlot(appCtx)
        if (!curSlot.isSacredLocked) return true
        val pausedTitle = live?.title?.trim().orEmpty().ifBlank {
            SpotifyPrefsStore.getNowPlayingWidgetTitle(appCtx).orEmpty()
        }
        val pausedArtist = live?.artist?.trim().orEmpty().ifBlank {
            SpotifyPrefsStore.getNowPlayingWidgetArtist(appCtx).orEmpty()
        }
        return pausedTitle.isNotBlank() &&
            MoodDialMatrix.isMorningSacredVerified(pausedTitle, pausedArtist, "")
    }

    private fun shouldResumeRecentTrackInCar(appCtx: Context, live: ActiveTrackState?): Boolean {
        val curSlot = MoodDialMatrix.detectMicroSlot(appCtx)
        val sameSlotRecent = SpotifyPrefsStore.wasPausedInSameSlotWithinMs(
            appCtx,
            curSlot.name,
            5L * 60L * 1000L
        )
        val sacredSafe = isSacredSafeForCurrentSlot(appCtx, live)
        val hasPaused = (live != null && live.title.isNotBlank()) ||
            !SpotifyPrefsStore.getNowPlayingWidgetTitle(appCtx).isNullOrBlank() ||
            hasRealSessionMetadataTitle()
        val recentlyPlayingOnPhone = (System.currentTimeMillis() - tracker.getLastActivePlayMs()) in 1L..(3L * 60L * 1000L)
        val ok = ((hasPaused && sameSlotRecent) || recentlyPlayingOnPhone) && sacredSafe
        DriveDiagnosticsLog.record(
            appCtx,
            "CAR_DECIDE",
            "slot=${curSlot.name} hasPaused=$hasPaused sameSlot5m=$sameSlotRecent recentPlay3m=$recentlyPlayingOnPhone sacredSafe=$sacredSafe -> ${if (ok) "RESUME" else "FRESH_BEATFLOW"}"
        )
        return ok
    }

    private fun scheduleAutoPlayOnCarConnect() {
        val appCtx = applicationContext
        if (SpotifyMoodEngine.hasPendingBgWake() && !isPhoneCallActive()) {
            autoConnectJob?.cancel()
            autoConnectJob = serviceScope.launch {
                delay(1_400L)
                if (!isPhoneCallActive()) {
                    val handoffOk = SpotifyMoodEngine.completePendingBgWakeOnCarConnect(appCtx)
                    if (!handoffOk && !isRollingCommand && !SpotifyMoodEngine.isRollInFlightOrRecent()) {
                        val liveNow = tracker.getCurrentState()
                        val needFresh = !isSacredSafeForCurrentSlot(appCtx, liveNow) ||
                            liveNow == null || !liveNow.isPlaying
                        if (needFresh) {
                            DriveDiagnosticsLog.record(
                                appCtx,
                                "AA_AUTOPLAY",
                                "Pending handoff did not switch track -> rolling fresh BeatFlow",
                                flushNow = true
                            )
                            SpotifyPrefsStore.setLastAndroidAutoTriggerMs(appCtx, System.currentTimeMillis())
                            triggerDriveMood(MoodPreset.AUTO_PILOT)
                        }
                    }
                }
            }
            return
        }
        if (!SpotifyPrefsStore.isAndroidAutoAutoPlayEnabled(appCtx)) return
        val now = System.currentTimeMillis()
        val pendingWeakRetry = SpotifyMoodEngine.hasPendingWeakSignalRetry()
        // BeatWall v31.1.4 + v31.7.11: 90s anti-double-trigger debounce (bypassed if BT hit Wi-Fi->5G weak-signal drop)
        if (!pendingWeakRetry && now - SpotifyPrefsStore.getLastAndroidAutoTriggerMs(appCtx) < 90_000L) return
        if (isPhoneCallActive() || isRollingCommand || SpotifyMoodEngine.isRollInFlightOrRecent()) return
        val curLive = tracker.getCurrentState()
        if (curLive != null && curLive.isPlaying) return

        SpotifyPrefsStore.setLastAndroidAutoTriggerMs(appCtx, now)
        autoConnectJob?.cancel()
        autoConnectJob = serviceScope.launch {
            delay(2_200L)
            if (isPhoneCallActive() || isRollingCommand || SpotifyMoodEngine.isRollInFlightOrRecent()) {
                DriveDiagnosticsLog.record(appCtx, "AA_AUTOPLAY", "Skipped: call/roll already active")
                return@launch
            }
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am?.isMusicActive == true) {
                DriveDiagnosticsLog.record(appCtx, "AA_AUTOPLAY", "Skipped: audio already playing")
                return@launch
            }
            val liveAfter = tracker.getCurrentState()
            if (liveAfter != null && liveAfter.isPlaying) return@launch

            val isWeakRetryNow = pendingWeakRetry || SpotifyMoodEngine.hasPendingWeakSignalRetry()
            if (isWeakRetryNow) {
                SpotifyMoodEngine.clearPendingWeakSignalRetry(appCtx)
                DriveDiagnosticsLog.record(appCtx, "AA_AUTOPLAY", "Retrying fresh BeatFlow after BT weak-signal handover", flushNow = true)
                triggerDriveMood(MoodPreset.AUTO_PILOT)
                return@launch
            }

            if (shouldResumeRecentTrackInCar(appCtx, liveAfter)) {
                if (tracker.resumePlayback()) return@launch
                if (SpotifyMoodEngine.resumePausedSpotifyPlayback(appCtx)) return@launch
            }
            DriveDiagnosticsLog.record(appCtx, "AA_AUTOPLAY", "Rolling fresh BeatFlow on car connect", flushNow = true)
            triggerDriveMood(MoodPreset.AUTO_PILOT)
        }
    }

    private fun schedulePostAssistantResume(delayMs: Long = 1_500L) {
        assistantResumeJob?.cancel()
        val appCtx = applicationContext
        assistantResumeJob = serviceScope.launch {
            delay(delayMs)
            if ((!androidAutoConnected && !isActuallyInCarMode()) || isRollingCommand) return@launch
            if (assistantAudioActive || isAssistantMicRecordingNow() || isPhoneCallActive()) return@launch
            if (!SpotifyPrefsStore.isAndroidAutoReverseResumeEnabled(appCtx)) return@launch
            val live = tracker.getCurrentState()
            if (live != null && live.isPlaying) {
                wasPlayingBeforeLastPause = false
                return@launch
            }
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am?.isMusicActive == true) return@launch
            wasPlayingBeforeLastPause = false
            val ok = tracker.resumePlayback()
            val webOk = if (!ok) SpotifyMoodEngine.resumePausedSpotifyPlayback(appCtx) else false
            DriveDiagnosticsLog.record(
                appCtx,
                "ASSISTANT_AUDIO",
                "Auto-resumed after Gemini/Voice reply (localOk=$ok webOk=$webOk)",
                flushNow = true
            )
        }
    }

    private fun hasRealSessionMetadataTitle(): Boolean {
        val metaTitle = try {
            mediaSession.controller?.metadata?.getString(MediaMetadataCompat.METADATA_KEY_TITLE).orEmpty().trim()
        } catch (_: Throwable) {
            ""
        }
        return metaTitle.isNotBlank() &&
            !metaTitle.equals("BeatWall MoodDial", ignoreCase = true) &&
            !metaTitle.startsWith("Rolling ", ignoreCase = true)
    }

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>
    ) {
        result.detach()
        serviceScope.launch {
            val items = mutableListOf<MediaBrowserCompat.MediaItem>()
            try {
            when (parentId) {
                ROOT_ID -> {
                    // BeatWall v31.7.8 — Flat 4-Tab Highway Cockpit (6-6-6-4), ZERO nested folders!
                    items.add(buildBrowsableTab(TAB_DRIVE, "Drive", R.drawable.ic_auto_tab_drive, CONTENT_STYLE_GRID_ITEM_HINT_VALUE))
                    items.add(buildBrowsableTab(TAB_MIX, "Mix", R.drawable.ic_auto_tab_moods, CONTENT_STYLE_GRID_ITEM_HINT_VALUE))
                    items.add(buildBrowsableTab(TAB_CHILL, "Chill", R.drawable.ic_auto_tab_chill, CONTENT_STYLE_GRID_ITEM_HINT_VALUE))
                    items.add(buildBrowsableTab(TAB_AI_DJ, "Vibe", R.drawable.ic_auto_tab_ai, CONTENT_STYLE_LIST_ITEM_HINT_VALUE))
                }
                TAB_DRIVE -> {
                    // Tab 1 (6 tiles): Row 1 (BeatFlow, Sambalpuri, Energetic) · Row 2 (English, Odia, Hindi)
                    val slot = MoodDialMatrix.detectMicroSlot(applicationContext)
                    lastNotifiedDriveSlot = slot.name
                    val curPref = SpotifyPrefsStore.getPlayerPref(applicationContext)
                    val playerBadge = when {
                        SpotifyMoodEngine.isQuotaExceededCooldown(applicationContext) -> "● Offline Mix"
                        curPref == MoodPlayerPref.YT_MUSIC -> "● YTM"
                        else -> "● Spotify"
                    }
                    items.add(
                        buildPlayableItem(
                            mediaId = "$PREFIX_MOOD${MoodPreset.AUTO_PILOT.id}",
                            title = "BeatFlow",
                            subtitle = "$playerBadge · ${slot.shortLabel}",
                            monogram = "▶",
                            accentColor = 0xFF059669.toInt(),
                            secondaryColor = 0xFF0D9488.toInt()
                        )
                    )
                    for (entry in TAB1_DRIVE_MOODS) {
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
                TAB_MIX -> {
                    // Tab 2 (6 tiles, 3x2): Row 1 (Vedic Mantras, Shakti Tandav, Mashups) · Row 2 (Sacred, DJ & EDM, Drive Together)
                    for (entry in TAB2_MIX_MOODS) {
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
                    items.add(
                        buildPlayableItem(
                            mediaId = ACTION_DRIVE_TOGETHER,
                            title = "Drive Together",
                            subtitle = "Romantic · 2000s · Odia",
                            monogram = "💑",
                            accentColor = 0xFFDB2777.toInt(),
                            secondaryColor = 0xFF9D174D.toInt()
                        )
                    )
                }
                TAB_CHILL -> {
                    // Tab 3 (6 tiles): Row 1 (Monsoon Drive, Gold 2000s, Unplugged) · Row 2 (Soothing, Classical, South Folk)
                    for (entry in TAB3_CHILL_MOODS) {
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
                TAB_AI_DJ -> {
                    // BeatWall v30.7 — ZERO-SCROLL 3-Row Live Steering (no Recent Searches clutter!)
                    items.add(
                        buildPlayableItem(
                            mediaId = ACTION_AI_UPBEAT,
                            title = "⚡ More Upbeat",
                            subtitle = "Raise BPM & energy from current song",
                            monogram = "⚡",
                            accentColor = 0xFFEA580C.toInt(),
                            secondaryColor = 0xFFC2410C.toInt()
                        )
                    )
                    items.add(
                        buildPlayableItem(
                            mediaId = ACTION_AI_CALM,
                            title = "🌙 Slow It Down",
                            subtitle = "Shift to soothing acoustic & lower BPM",
                            monogram = "🌙",
                            accentColor = 0xFF0D9488.toInt(),
                            secondaryColor = 0xFF0F766E.toInt()
                        )
                    )
                    items.add(
                        buildPlayableItem(
                            mediaId = ACTION_RADIO,
                            title = "📻 More Like This",
                            subtitle = "Start radio from current track",
                            monogram = "◎",
                            accentColor = 0xFF7C3AED.toInt(),
                            secondaryColor = 0xFF5B21B6.toInt()
                        )
                    )
                    val curPref = SpotifyPrefsStore.getPlayerPref(applicationContext)
                    val curPlayerLabel = if (curPref == MoodPlayerPref.YT_MUSIC) "YT Music → Tap for Spotify" else "Spotify → Tap for YT Music"
                    items.add(
                        buildPlayableItem(
                            mediaId = ACTION_SWITCH_PLAYER,
                            title = "🔀 Switch Player",
                            subtitle = curPlayerLabel,
                            monogram = "⇄",
                            accentColor = 0xFF0284C7.toInt(),
                            secondaryColor = 0xFF0369A1.toInt()
                        )
                    )
                }
            }
            } catch (t: Throwable) {
                DriveDiagnosticsLog.record(applicationContext, "AA_CHILDREN_ERR", "parent=$parentId err=${t.javaClass.simpleName}")
            } finally {
                try {
                    result.sendResult(items)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private val sessionCallback = object : MediaSessionCompat.Callback() {
        override fun onPlay() {
            if (isRollingCommand || SpotifyMoodEngine.isRollInFlightOrRecent()) {
                DriveDiagnosticsLog.record(applicationContext, "ON_PLAY", "Skipped: BeatFlow roll already in flight")
                return
            }
            val prevManualPauseMs = userPausedAtMs
            userPausedAtMs = 0L
            wasPlayingBeforeLastPause = false
            assistantResumeJob?.cancel()
            val cur = tracker.getCurrentState()
            if (cur != null && cur.isPlaying) {
                DriveDiagnosticsLog.record(applicationContext, "ON_PLAY", "Already playing '${cur.title.take(32)}'")
                return
            }
            val justManuallyPaused = prevManualPauseMs > 0L && (System.currentTimeMillis() - prevManualPauseMs) < 5L * 60L * 1000L
            val allowResume = (justManuallyPaused && isSacredSafeForCurrentSlot(applicationContext, cur)) || shouldResumeRecentTrackInCar(applicationContext, cur)
            if (allowResume) {
                DriveDiagnosticsLog.record(applicationContext, "ON_PLAY", "Resuming recent track (manualRecent=$justManuallyPaused)")
                val ok = tracker.resumePlayback()
                if (ok) return
                serviceScope.launch {
                    val webOk = SpotifyMoodEngine.resumePausedSpotifyPlayback(applicationContext)
                    if (!webOk) {
                        triggerDriveMood(MoodPreset.AUTO_PILOT)
                    }
                }
                return
            }
            DriveDiagnosticsLog.record(applicationContext, "ON_PLAY", "Stale/new slot -> rolling fresh BeatFlow", flushNow = true)
            triggerDriveMood(MoodPreset.AUTO_PILOT)
        }

        override fun onPause() {
            assistantResumeJob?.cancel()
            val wasPlaying = tracker.getCurrentState()?.isPlaying == true || lastMirroredWasPlaying
            // v31.9.1: Only record manual pause timestamp when audio was actually playing (ignore ghost AA onPause)
            if (wasPlaying) {
                userPausedAtMs = System.currentTimeMillis()
            } else {
                userPausedAtMs = 0L
            }
            wasPlayingBeforeLastPause = wasPlaying
            DriveDiagnosticsLog.record(applicationContext, "ON_PAUSE", "onPause received (wasPlaying=$wasPlaying)")
            tracker.pauseIfPlaying()
        }

        override fun onStop() {
            userPausedAtMs = System.currentTimeMillis()
            wasPlayingBeforeLastPause = false
            assistantResumeJob?.cancel()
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
                            mainHandler.postDelayed(playbackWatchdogRunnable, 9000L)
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
                CUSTOM_ACTION_PIVOT -> triggerDrivePivot()
                CUSTOM_ACTION_NEXT_MOOD -> triggerDriveNextMood()
                CUSTOM_ACTION_AUTOPILOT -> triggerDriveMood(MoodPreset.AUTO_PILOT)
                CUSTOM_ACTION_SWITCH_PLAYER -> triggerDriveSwitchPlayer()
            }
        }

        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
            val id = mediaId ?: return
            when {
                id == ACTION_RADIO -> triggerDriveRadio()
                id == ACTION_LOVE -> triggerDriveLove()
                id == ACTION_DRIVE_TOGETHER -> {
                    activeMoodPillLabel = "TOGETHER"; activeMoodPillSetAtMs = System.currentTimeMillis()
                    triggerDriveSearch("romantic hindi 2000s gold odia couple long drive", recordInRecents = false)
                }
                id == ACTION_FAMILY_CLASSICS -> {
                    activeMoodPillLabel = "FAMILY"; activeMoodPillSetAtMs = System.currentTimeMillis()
                    triggerDriveSearch("evergreen family classics hindi odia Kishore Lata Rafi Akshaya Mohanty", recordInRecents = false)
                }
                id == ACTION_AI_UPBEAT -> {
                    activeMoodPillLabel = "UPBEAT"; activeMoodPillSetAtMs = System.currentTimeMillis()
                    triggerDriveSearch("more upbeat than this", recordInRecents = false)
                }
                id == ACTION_AI_CALM -> {
                    activeMoodPillLabel = "CALM"; activeMoodPillSetAtMs = System.currentTimeMillis()
                    triggerDriveSearch("slow it down acoustic calm", recordInRecents = false)
                }
                id == ACTION_AI_PIVOT -> triggerDrivePivot()
                id == ACTION_SWITCH_PLAYER -> triggerDriveSwitchPlayer()
                id.startsWith(PREFIX_AI_SEARCH) -> triggerDriveSearch(id.removePrefix(PREFIX_AI_SEARCH))
                id.startsWith(PREFIX_MOOD) -> {
                    val preset = MoodPreset.fromId(id.removePrefix(PREFIX_MOOD))
                    triggerDriveMood(preset)
                }
                else -> triggerDriveMood(MoodPreset.AUTO_PILOT)
            }
        }

        override fun onPlayFromSearch(query: String?, extras: Bundle?) {
            val raw = query?.trim().orEmpty()
            if (raw.isBlank()) {
                triggerDriveMood(MoodPreset.AUTO_PILOT)
                return
            }
            val stripped = raw
                .replace(Regex("""^(?:please\s+)?(?:play|put\s+on|listen\s+to)\s+(?:some\s+)?""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s+(?:on|in|with)\s+beatwall$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s+(?:songs?|music|tracks?)$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s+"""), " ")
                .trim()
            val clean = stripped.ifBlank { raw }
            DriveDiagnosticsLog.record(applicationContext, "VOICE_SEARCH", "raw='${raw.take(40)}' clean='${clean.take(40)}'", channel = DiagChannel.DRIVE)
            val low = clean.lowercase(Locale.US)
            if ("drive together" in low || "together" in low || "with wife" in low || "couple" in low || "romantic drive" in low) {
                activeMoodPillLabel = "TOGETHER"; activeMoodPillSetAtMs = System.currentTimeMillis()
                triggerDriveSearch("romantic hindi 2000s gold odia couple long drive", recordInRecents = false)
                return
            }
            if ("family" in low || "elders" in low || "parents" in low || "evergreen classics" in low) {
                activeMoodPillLabel = "FAMILY"; activeMoodPillSetAtMs = System.currentTimeMillis()
                triggerDriveSearch("evergreen family classics hindi odia Kishore Lata Rafi Akshaya Mohanty", recordInRecents = false)
                return
            }
            val matchedPreset = matchVoicePreset(clean)
            if (matchedPreset != null) {
                triggerDriveMood(matchedPreset)
            } else {
                activeMoodPillLabel = "AI DJ"; activeMoodPillSetAtMs = System.currentTimeMillis()
                triggerDriveSearch(clean)
            }
        }
    }

    private fun triggerDriveNextMood() {
        val curSlot = MoodDialMatrix.detectMicroSlot(applicationContext)
        val cycle = if (curSlot.isSacredLocked) {
            listOf(MoodPreset.AUTO_PILOT, MoodPreset.VEDIC_MANTRAS, MoodPreset.SACRED, MoodPreset.SHAKTI_TANDAV)
        } else {
            listOf(
                MoodPreset.AUTO_PILOT,
                MoodPreset.SAMBALPURI,
                MoodPreset.ENERGETIC,
                MoodPreset.ODIA,
                MoodPreset.GOLD_2000S,
                MoodPreset.DJ_EDM
            )
        }
        val curPreset = MoodPreset.fromId(SpotifyPrefsStore.getActiveMoodId(applicationContext))
        val curIdx = cycle.indexOf(curPreset)
        val nextPreset = cycle[(curIdx + 1) % cycle.size]
        DriveDiagnosticsLog.record(applicationContext, "AA_NEXT_MOOD", "${curPreset.shortLabel} -> ${nextPreset.shortLabel}")
        triggerDriveMood(nextPreset)
    }

    private fun triggerDrivePivot() {
        val appCtx = applicationContext
        val seq = commandSeq.incrementAndGet()
        activeCommandJob?.cancel()
        isRollingCommand = true
        updateSessionStatus("Pivoting Vibe...", "AI DJ · ReccoBeats + Groq", PlaybackStateCompat.STATE_BUFFERING)
        activeCommandJob = serviceScope.launch {
            try {
                val res = SpotifyMoodEngine.triggerManualPivotVibe(appCtx)
                if (seq == commandSeq.get()) {
                    isRollingCommand = false
                    updateSessionStatus(res.dnaSummary.ifBlank { "DJ · Pivoted" }, res.message, if (res.success) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED)
                }
            } catch (_: Throwable) {
                if (seq == commandSeq.get()) isRollingCommand = false
            }
        }
    }

    private fun triggerDriveSwitchPlayer() {
        val appCtx = applicationContext
        val cur = SpotifyPrefsStore.getPlayerPref(appCtx)
        val next = if (cur == MoodPlayerPref.YT_MUSIC) MoodPlayerPref.SPOTIFY else MoodPlayerPref.YT_MUSIC
        SpotifyPrefsStore.setPlayerPref(appCtx, next)
        val label = if (next == MoodPlayerPref.YT_MUSIC) "YouTube Music" else "Spotify"
        MoodDialWidgetProvider.refreshAllWidgets(appCtx)
        notifyChildrenChanged(TAB_AI_DJ)
        mainHandler.post {
            Toast.makeText(appCtx, "Player → $label", Toast.LENGTH_SHORT).show()
            updateSessionStatus("Player → $label", "BeatWall AI DJ", PlaybackStateCompat.STATE_PAUSED)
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

    private fun triggerDriveSearch(query: String, recordInRecents: Boolean = true) {
        val appCtx = applicationContext
        val seq = commandSeq.incrementAndGet()
        activeCommandJob?.cancel()
        isRollingCommand = true
        SpotifyPrefsStore.setAudioRouteContext(appCtx, "CAR")
        if (recordInRecents) SpotifyPrefsStore.recordRecentSearch(appCtx, query)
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
                    mainHandler.postDelayed(playbackWatchdogRunnable, 9000L)
                }
            } else {
                val isAuthError = res.message.contains("Connect Spotify", ignoreCase = true) ||
                    res.message.contains("expired", ignoreCase = true)
                if (isAuthError) {
                    updateSessionStatus(title, res.message, PlaybackStateCompat.STATE_ERROR, res.message)
                } else {
                    // Never trap the driver behind a scary "Back to browse" error wall on a 5G hiccup — stay calmly paused for 1-tap Play
                    updateSessionStatus(title, res.message, PlaybackStateCompat.STATE_PAUSED, null)
                }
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
        activeMoodPillLabel = resolveShortPillLabel(preset); activeMoodPillSetAtMs = System.currentTimeMillis()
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
            .setActiveQueueItemId(activeQueueItemId)
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_LOVE,
                    if (currentTrackLoved) "Loved ♥" else "Love Track",
                    if (currentTrackLoved) R.drawable.ic_auto_love else R.drawable.ic_auto_love_outline
                ).build()
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_DISLIKE,
                    "Dislike & Skip",
                    R.drawable.ic_auto_dislike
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
                    CUSTOM_ACTION_NEXT_MOOD,
                    "Next Mood",
                    R.drawable.ic_auto_tab_moods
                ).build()
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_PIVOT,
                    "Pivot Vibe",
                    R.drawable.ic_auto_pivot
                ).build()
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_AUTOPILOT,
                    "Fresh BeatFlow",
                    R.drawable.ic_auto_tab_drive
                ).build()
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    CUSTOM_ACTION_SWITCH_PLAYER,
                    "Switch Player",
                    R.drawable.ic_auto_tab_ai
                ).build()
            )
        if (!errorMessage.isNullOrBlank()) {
            val friendlyError = when {
                errorMessage.contains("502") || errorMessage.contains("503") || errorMessage.contains("504") ->
                    "Spotify is busy — tap again in a moment"
                errorMessage.contains("429") ->
                    "Spotify cooling down — offline mix ready"
                else -> errorMessage
            }
            builder.setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR, friendlyError)
        }
        return builder.build()
    }

    private fun matchVoicePreset(raw: String): MoodPreset? {
        val low = raw.lowercase(Locale.US)
        return when {
            "mashup" in low || "medley" in low || "chetas" in low -> MoodPreset.MASHUPS
            "long drive" in low || "monsoon" in low || "rain" in low || "highway" in low -> MoodPreset.MONSOON_DRIVE
            "beatflow" in low || "beat flow" in low || "flow" in low || "auto" in low || "drive" in low || "pilot" in low -> MoodPreset.AUTO_PILOT
            "sambalpuri" in low || "rangabati" in low -> MoodPreset.SAMBALPURI
            "south" in low || "telugu" in low || "tamil" in low -> MoodPreset.SOUTH_FOLK
            "2000" in low || "gold" in low || "nostalgia" in low -> MoodPreset.GOLD_2000S
            "odia" in low || "oriya" in low -> MoodPreset.ODIA
            "vedic" in low || "mantra" in low || "stotram" in low || "suktam" in low || "rudram" in low || "sanskrit" in low || "bhairav" in low || "narasimha" in low || "dim dim" in low -> MoodPreset.VEDIC_MANTRAS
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

    private fun buildBrowsableTab(
        mediaId: String,
        title: String,
        iconRes: Int,
        playableStyleHint: Int = CONTENT_STYLE_GRID_ITEM_HINT_VALUE
    ): MediaBrowserCompat.MediaItem {
        val iconUri = Uri.parse("android.resource://$packageName/$iconRes")
        val extras = Bundle().apply {
            putInt(CONTENT_STYLE_PLAYABLE_HINT, playableStyleHint)
        }
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId(mediaId)
            .setTitle(title)
            .setIconUri(iconUri)
            .setExtras(extras)
            .build()
        return MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_BROWSABLE)
    }

    private fun buildBrowsableTile(
        mediaId: String,
        title: String,
        subtitle: String,
        monogram: String,
        accentColor: Int,
        secondaryColor: Int
    ): MediaBrowserCompat.MediaItem {
        val extras = Bundle().apply {
            putInt(CONTENT_STYLE_PLAYABLE_HINT, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
        }
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId(mediaId)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIconBitmap(getEditorialTileBitmap(mediaId, monogram, accentColor, secondaryColor))
            .setExtras(extras)
            .build()
        return MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_BROWSABLE)
    }

    private fun buildPlayableItem(
        mediaId: String,
        title: String,
        subtitle: String,
        monogram: String,
        accentColor: Int,
        secondaryColor: Int,
        groupTitle: String? = null
    ): MediaBrowserCompat.MediaItem {
        val descBuilder = MediaDescriptionCompat.Builder()
            .setMediaId(mediaId)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIconBitmap(getEditorialTileBitmap(mediaId, monogram, accentColor, secondaryColor))
        if (!groupTitle.isNullOrBlank()) {
            descBuilder.setExtras(Bundle().apply {
                putString(CONTENT_STYLE_GROUP_TITLE_HINT, groupTitle)
            })
        }
        return MediaBrowserCompat.MediaItem(descBuilder.build(), MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
    }

    /**
     * BeatWall v27.3 — Chroma-Boosted Vibrant Artwork for Android Auto Coolwalk.
     * Android Auto derives its full-screen Now Playing blurred backdrop directly from METADATA_KEY_ALBUM_ART.
     * Boosting chromatic saturation (+22%) & framing with a rich album-palette luminous border makes the entire
     * car infotainment screen glow with vibrant color—even on darker Bollywood/Indie covers!
     */
    private fun resolveShortPillLabel(preset: MoodPreset): String {
        return when (preset) {
            MoodPreset.AUTO_PILOT -> resolveSlotPillText(MoodDialMatrix.detectMicroSlot(applicationContext))
            MoodPreset.SACRED -> "SACRED"
            MoodPreset.SHAKTI_TANDAV -> "SHAKTI"
            MoodPreset.VEDIC_MANTRAS -> "VEDIC"
            MoodPreset.SAMBALPURI -> "SAMBALPURI"
            MoodPreset.ODIA -> "ODIA"
            MoodPreset.GOLD_2000S -> "2000s GOLD"
            MoodPreset.HINDI -> "HINDI"
            MoodPreset.MONSOON_DRIVE -> "LONG DRIVE"
            MoodPreset.ENERGETIC -> "POWER MIX"
            MoodPreset.SOUTH_FOLK -> "SOUTH"
            MoodPreset.UNPLUGGED -> "UNPLUGGED"
            MoodPreset.ENGLISH -> "ENGLISH"
            MoodPreset.MASHUPS -> "MASHUPS"
            MoodPreset.DJ_EDM -> "DJ & BASS"
            MoodPreset.CLASSICAL -> "CLASSICAL"
            MoodPreset.SOOTHING -> "CALM"
        }
    }

    private fun resolveSlotPillText(slot: MicroSlot): String {
        return when (slot) {
            MicroSlot.PRE_DAWN -> "PRE-DAWN"
            MicroSlot.SUNRISE_BHAKTI -> "SUNRISE"
            MicroSlot.MORNING_SHAKTI_8AM -> "8 AM SHAKTI"
            MicroSlot.LATE_MORNING_SACRED -> "SACRED"
            MicroSlot.MID_MORNING_CLARITY -> "MORNING"
            MicroSlot.MIDDAY_HOME_1PM -> "1 PM HOME"
            MicroSlot.POST_LUNCH_GROOVE -> "AFTERNOON"
            MicroSlot.AFTERNOON_LIFT -> "LIFT"
            MicroSlot.EVENING_SAMBALPURI_5PM -> "5 PM ODISHA"
            MicroSlot.SUNSET_SURGE -> "SUNSET"
            MicroSlot.NIGHT_HOME_8PM -> "8 PM HOME"
            MicroSlot.POST_DINNER_UNPLUGGED -> "UNPLUGGED"
            MicroSlot.LATE_EVENING_CALM -> "NIGHT CRUISE"
            MicroSlot.DEEP_NIGHT_SLEEP -> "HIGHWAY"
        }
    }

    private fun resolveLivePillLabel(): String {
        val cur = activeMoodPillLabel.trim()
        val fresh = activeMoodPillSetAtMs > 0L && (System.currentTimeMillis() - activeMoodPillSetAtMs) < 2L * 60L * 60L * 1000L
        if (cur.isNotBlank() && fresh) return cur.take(14)
        return resolveSlotPillText(MoodDialMatrix.detectMicroSlot(applicationContext))
    }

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
        val pillText = resolveLivePillLabel()
        val key = "${state.trackKey}_${rawCover.generationId}_$pillText"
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

        // BeatWall v30.8 — Subtle semi-transparent Mood Pill at bottom-left of album art
        if (pillText.isNotBlank()) {
            val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 26f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                letterSpacing = 0.05f
            }
            val textW = pillTextPaint.measureText(pillText)
            val padH = 18f
            val pillH = 44f
            val left = 22f
            val bottom = size - 22f
            val top = bottom - pillH
            val right = (left + textW + padH * 2f).coerceAtMost(size - 22f)
            val pillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xC40A0D16.toInt()
            }
            val pillStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = 0x66FFFFFF
            }
            canvas.drawRoundRect(left, top, right, bottom, 22f, 22f, pillBg)
            canvas.drawRoundRect(left, top, right, bottom, 22f, 22f, pillStroke)
            val pfm = pillTextPaint.fontMetrics
            val textY = (top + bottom) * 0.5f - (pfm.ascent + pfm.descent) * 0.5f
            canvas.drawText(pillText, left + padH, textY, pillTextPaint)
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

        // BeatWall v30.6 — High-Contrast Daylight Jewel Tile (unmistakable color-coding in bright sunlight)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                ColorUtils.blendARGB(colorA, 0xFF0B0D14.toInt(), 0.20f),
                ColorUtils.blendARGB(colorB, 0xFF07080D.toInt(), 0.34f),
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
                monogram.length >= 3 -> 78f
                monogram.length == 2 -> 94f
                else -> 122f
            }
        }
        val fm = textPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(monogram, cx, baseline, textPaint)

        if (iconCache.size >= 48) {
            val staleKey = iconCache.keys.firstOrNull { it != key }
            if (staleKey != null) {
                // BeatWall v31.2.6: Drop reference only (no .recycle()) so in-flight
                // Android Auto Binder Parcel writes never crash on a recycled bitmap.
                iconCache.remove(staleKey)
            }
        }
        iconCache[key] = bmp
        return bmp
    }

    private data class MoodCardSpec(
        val preset: MoodPreset,
        val subtitle: String,
        val monogram: String,
        val accentColor: Int,
        val secondaryColor: Int,
        val groupTitle: String
    )

    companion object {
        @Volatile private var externalUserPausedAtMs: Long = 0L

        fun notifyExternalUserPause() {
            externalUserPausedAtMs = System.currentTimeMillis()
        }

        private const val ROOT_ID = "beatwall_root"
        private const val TAB_DRIVE = "tab_drive"
        private const val TAB_MIX = "tab_mix"
        private const val TAB_CHILL = "tab_chill"
        private const val TAB_AI_DJ = "tab_ai_dj"
        private const val ACTION_DRIVE_TOGETHER = "action:drive_together"
        private const val ACTION_FAMILY_CLASSICS = "action:family_classics"
        private const val ACTION_AI_UPBEAT = "action:ai_upbeat"
        private const val ACTION_AI_CALM = "action:ai_calm"
        private const val ACTION_AI_PIVOT = "action:ai_pivot"
        private const val ACTION_SWITCH_PLAYER = "action:switch_player"
        private const val PREFIX_AI_SEARCH = "aisearch:"
        private const val CUSTOM_ACTION_NEXT_MOOD = "com.beatwall.lyrics.AUTO_NEXT_MOOD"
        private const val CUSTOM_ACTION_PIVOT = "com.beatwall.lyrics.AUTO_PIVOT"
        private const val CUSTOM_ACTION_AUTOPILOT = "com.beatwall.lyrics.AUTO_PILOT_NOW"
        private const val CUSTOM_ACTION_SWITCH_PLAYER = "com.beatwall.lyrics.AUTO_SWITCH_PLAYER"
        private const val PREFIX_MOOD = "play:"
        private const val ACTION_RADIO = "action:radio"
        private const val ACTION_LOVE = "action:love"
        private const val CUSTOM_ACTION_LOVE = "com.beatwall.lyrics.AUTO_LOVE"
        private const val CUSTOM_ACTION_RADIO = "com.beatwall.lyrics.AUTO_RADIO"
        private const val CUSTOM_ACTION_DISLIKE = "com.beatwall.lyrics.AUTO_DISLIKE"

        @Volatile var isAndroidAutoConnectedNow: Boolean = false

        private const val CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        private const val CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        private const val CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        private const val CONTENT_STYLE_LIST_ITEM_HINT_VALUE = 1
        private const val CONTENT_STYLE_GRID_ITEM_HINT_VALUE = 2
        private const val CONTENT_STYLE_GROUP_TITLE_HINT = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"
        private const val BROWSER_SERVICE_EXTRAS_KEY_SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"

        private val TAB1_DRIVE_MOODS = listOf(
            MoodCardSpec(MoodPreset.SAMBALPURI, "Western Odisha", "🥁", 0xFFBE185D.toInt(), 0xFFE11D48.toInt(), "Drive"),
            MoodCardSpec(MoodPreset.ENERGETIC, "Energetic Hits", "⚡", 0xFFDC2626.toInt(), 0xFFEA580C.toInt(), "Drive"),
            MoodCardSpec(MoodPreset.ENGLISH, "Global Pop & Rock", "EN", 0xFF1D4ED8.toInt(), 0xFF0284C7.toInt(), "Drive"),
            MoodCardSpec(MoodPreset.ODIA, "Odia Melodies", "ଓ", 0xFF0284C7.toInt(), 0xFF0891B2.toInt(), "Drive"),
            MoodCardSpec(MoodPreset.HINDI, "Hindi Melodies", "हिं", 0xFFEA580C.toInt(), 0xFFD97706.toInt(), "Drive")
        )

        private val TAB2_MIX_MOODS = listOf(
            MoodCardSpec(MoodPreset.VEDIC_MANTRAS, "Ancient Sanskrit", "वेद", 0xFF991B1B.toInt(), 0xFFD97706.toInt(), "Mix"),
            MoodCardSpec(MoodPreset.SHAKTI_TANDAV, "Rudra & Power", "🔱", 0xFFB91C1C.toInt(), 0xFFEA580C.toInt(), "Mix"),
            MoodCardSpec(MoodPreset.MASHUPS, "Bollywood Mixes", "🎛", 0xFFC2410C.toInt(), 0xFFBE123C.toInt(), "Mix"),
            MoodCardSpec(MoodPreset.SACRED, "Divine & Bhakti", "ॐ", 0xFFD97706.toInt(), 0xFFF59E0B.toInt(), "Mix"),
            MoodCardSpec(MoodPreset.DJ_EDM, "Club & Bass", "DJ", 0xFF7C3AED.toInt(), 0xFFDB2777.toInt(), "Mix")
        )

        private val TAB3_CHILL_MOODS = listOf(
            MoodCardSpec(MoodPreset.MONSOON_DRIVE, "Highway & Rain", "🛣", 0xFF0369A1.toInt(), 0xFF1D4ED8.toInt(), "Chill"),
            MoodCardSpec(MoodPreset.GOLD_2000S, "2000s Classics", "00s", 0xFFB45309.toInt(), 0xFFCA8A04.toInt(), "Chill"),
            MoodCardSpec(MoodPreset.UNPLUGGED, "Acoustic & Live", "AC", 0xFF0D9488.toInt(), 0xFF059669.toInt(), "Chill"),
            MoodCardSpec(MoodPreset.SOOTHING, "Night Calm", "☾", 0xFF312E81.toInt(), 0xFF4F46E5.toInt(), "Chill"),
            MoodCardSpec(MoodPreset.CLASSICAL, "Ragas & Masters", "♪", 0xFF4F46E5.toInt(), 0xFF7C3AED.toInt(), "Chill"),
            MoodCardSpec(MoodPreset.SOUTH_FOLK, "Telugu & Tamil", "SF", 0xFFE11D48.toInt(), 0xFFEA580C.toInt(), "Chill")
        )

        private val MOOD_CARDS = TAB1_DRIVE_MOODS + TAB2_MIX_MOODS + TAB3_CHILL_MOODS
    }
}