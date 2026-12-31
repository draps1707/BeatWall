package com.beatwall.lyrics

import android.media.session.MediaSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.abs

data class ActiveTrackState(
    val trackKey: String,
    val packageName: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val processedArt: ProcessedArt?,
    val lyrics: List<LyricLine>,
    val isPlaying: Boolean,
    val showLyrics: Boolean,
    val basePositionMs: Long,
    val lastUpdateElapsedMs: Long,
    val playbackSpeed: Float,
    val isNotebookLm: Boolean = false,
    val isFetchingLyrics: Boolean = false,
    val isArtForCurrentTrack: Boolean = true,
    val pausedSinceMs: Long = 0L
) {
    fun isGracefullyPaused(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Boolean {
        return !isPlaying && pausedSinceMs > 0L && (nowElapsedMs - pausedSinceMs) >= 12_000L
    }

    fun currentLyricLineText(offsetMs: Long = 0L): String {
        if (lyrics.isEmpty()) return ""
        val idx = LrcParser.findLineIndex(lyrics, (currentPositionMs() + offsetMs).coerceAtLeast(0L))
        return if (idx in lyrics.indices) lyrics[idx].text.trim() else ""
    }
    fun currentPositionMs(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Long {
        val raw = if (!isPlaying) {
            basePositionMs.coerceAtLeast(0L)
        } else {
            val delta = (nowElapsedMs - lastUpdateElapsedMs).coerceAtLeast(0L)
            (basePositionMs + (delta * playbackSpeed).toLong()).coerceAtLeast(0L)
        }
        return if (durationMs > 0L) raw.coerceAtMost(durationMs) else raw
    }

    fun progressFraction(nowElapsedMs: Long = SystemClock.elapsedRealtime()): Float {
        if (durationMs <= 0L) return 0f
        return (currentPositionMs(nowElapsedMs).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }
}

class MediaSessionTracker private constructor(private val appContext: Context) {

    interface Listener {
        fun onTrackStateChanged(state: ActiveTrackState?)
    }

    private val allowedPackages = setOf(
        "com.spotify.music",
        "com.google.android.apps.youtube.music",
        "com.google.android.apps.labs.language.tailwind",
        "com.android.chrome",
        "com.google.android.googlequicksearchbox"
    )
    private val youtubePkg = "com.google.android.youtube"
    private val notebookLmPkg = "com.google.android.apps.labs.language.tailwind"
    private val browserAudioPkgs = setOf("com.android.chrome", "com.google.android.googlequicksearchbox")
    private val pauseGraceMs = 3_000L

    private fun isAllowedSession(controller: MediaController): Boolean {
        val pkg = controller.packageName
        if (pkg !in allowedPackages) return false
        if (pkg !in browserAudioPkgs) return true
        val meta = controller.metadata ?: return false
        val hay = listOf(
            meta.getString(MediaMetadata.METADATA_KEY_TITLE),
            meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
            meta.getString(MediaMetadata.METADATA_KEY_ARTIST),
            meta.getString(MediaMetadata.METADATA_KEY_ALBUM),
            meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        ).filterNotNull().joinToString(" ").lowercase()
        return hay.contains("notebooklm") || hay.contains("audio overview") || hay.contains("deep dive")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
    private fun isScreenInteractive(): Boolean = try { powerManager.isInteractive } catch (_: Throwable) { true }
    private val mediaSessionManager =
        appContext.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val lrcClient = LrcLibClient(appContext)
    private val artProcessor = ArtEffectProcessor()
    private val artCacheDir = File(appContext.cacheDir, "art_cache").apply { mkdirs() }
    private val maxArtCacheFiles = 100

    private val listeners = CopyOnWriteArraySet<Listener>()
    private var activeController: MediaController? = null
    // Watch ALL active allowed sessions (Spotify, YT Music, NotebookLM, etc.) so starting ANY app
    // immediately switches focus even when another app was previously paused.
    private val watchedControllers = HashMap<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private var lyricsJob: Job? = null
    private var artJob: Job? = null
    private var currentTrackKey: String? = null
    private var lyricsFetchedDurationMs: Long = -1L
    private var currentRawTitle: String = ""
    private var currentRawArtist: String = ""
    private var currentRawAlbum: String = ""
    private var artLoadedForTrackKey: String? = null
    private var pendingYouTubeArt: Pair<String, ProcessedArt>? = null
    private var currentArtSignature: String? = null
    private var currentState: ActiveTrackState? = null
    private var sessionsRegistered = false
    @Volatile private var lastActivePlayMs: Long = 0L

    fun getLastActivePlayMs(): Long = lastActivePlayMs

    private fun resyncPositionFromController(onlyIfDrifted: Boolean = false) {
        val ctrl = activeController ?: return
        val pb = ctrl.playbackState ?: return
        val existing = currentState ?: return
        val stateCode = pb.state
        if (stateCode == PlaybackState.STATE_STOPPED || stateCode == PlaybackState.STATE_NONE) return
        val freshPos = pb.position.coerceAtLeast(0L)
        val freshElapsed = pb.lastPositionUpdateTime.takeIf { it > 0L } ?: SystemClock.elapsedRealtime()
        val freshSpeed = pb.playbackSpeed.takeIf { it > 0f } ?: 1.0f
        val freshPlaying = isActivePlaybackState(stateCode)
        if (onlyIfDrifted && freshPlaying == existing.isPlaying) {
            val now = SystemClock.elapsedRealtime()
            val prevEst = existing.currentPositionMs(now)
            val newEst = if (!freshPlaying) freshPos else {
                val d = (now - freshElapsed).coerceAtLeast(0L)
                (freshPos + (d * freshSpeed).toLong()).coerceAtLeast(0L)
            }
            if (abs(newEst - prevEst) < 80L) return
        }
        val nextPausedSince = when {
            freshPlaying -> 0L
            existing.pausedSinceMs > 0L -> existing.pausedSinceMs
            else -> SystemClock.elapsedRealtime()
        }
        val updated = existing.copy(
            isPlaying = freshPlaying,
            basePositionMs = freshPos,
            lastUpdateElapsedMs = freshElapsed,
            playbackSpeed = freshSpeed,
            pausedSinceMs = nextPausedSince
        )
        currentState = updated
        notifyListeners(updated)
    }

    fun getCurrentState(): ActiveTrackState? = currentState

    private fun isActivePlaybackState(code: Int): Boolean {
        return code == PlaybackState.STATE_PLAYING ||
            code == PlaybackState.STATE_BUFFERING ||
            code == PlaybackState.STATE_CONNECTING
    }

    fun resyncNow() {
        mainHandler.post {
            val cur = currentState
            val ctrl = activeController
            if (ctrl == null || cur == null || !cur.isPlaying) {
                // BeatWall v25.3 — Always rescan active media sessions when returning Home without an active playing state
                // Fixes Spotify recreating its MediaSession token or waking from background within < 60s!
                refreshActiveSessions()
            } else {
                resyncPositionFromController(onlyIfDrifted = false)
            }
        }
    }

    private fun resolveBestController(): MediaController? {
        activeController?.let { return it }
        return try {
            if (!MediaListenerService.isEnabled(appContext)) return null
            val list = mediaSessionManager.getActiveSessions(MediaListenerService.componentName(appContext))
            val allowed = list.filter { isAllowedSession(it) }
            allowed.firstOrNull { isActivePlaybackState(it.playbackState?.state ?: PlaybackState.STATE_NONE) }
                ?: allowed.firstOrNull()
        } catch (_: Throwable) {
            null
        }
    }

    fun togglePlayPause(): Boolean {
        val ctrl = resolveBestController() ?: return false
        return try {
            val playing = ctrl.playbackState?.state == PlaybackState.STATE_PLAYING
            if (playing) ctrl.transportControls.pause() else ctrl.transportControls.play()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun resumePlayback(): Boolean {
        val ctrl = resolveBestController() ?: return false
        return try {
            val st = ctrl.playbackState?.state
            if (st != PlaybackState.STATE_PLAYING && st != PlaybackState.STATE_BUFFERING) {
                ctrl.transportControls.play()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun skipToNext(): Boolean {
        val ctrl = resolveBestController() ?: return false
        return try {
            ctrl.transportControls.skipToNext()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun skipToPrevious(): Boolean {
        val ctrl = resolveBestController() ?: return false
        return try {
            ctrl.transportControls.skipToPrevious()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun seekTo(posMs: Long): Boolean {
        val ctrl = resolveBestController() ?: return false
        return try {
            ctrl.transportControls.seekTo(posMs.coerceAtLeast(0L))
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun pauseIfPlaying(): Boolean {
        val ctrl = resolveBestController() ?: return false
        return try {
            val st = ctrl.playbackState?.state
            if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                ctrl.transportControls.pause()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun upgradeArtForWakeIfNeeded() {
        val tk = currentTrackKey ?: return
        val cur = currentState?.takeIf { it.trackKey == tk && !it.isNotebookLm } ?: return
        val existingArt = cur.processedArt ?: return
        if (!existingArt.isLightOnly) return
        val cover = existingArt.coverArt
        if (cover.isRecycled) return
        artJob?.cancel()
        artJob = scope.launch {
            val activeMood = com.beatwall.lyrics.spotify.MoodPreset.fromId(
                com.beatwall.lyrics.spotify.SpotifyPrefsStore.getActiveMoodId(appContext)
            )
            val artistGenres = com.beatwall.lyrics.spotify.SpotifyMoodEngine.lookupCachedGenres(cur.title)
            val fullProcessed = withContext(Dispatchers.Default) {
                artProcessor.process(cover, activeMood, artistGenres, lightOnly = false)
            }
            if (tk != currentTrackKey) return@launch
            val latest = currentState?.takeIf { it.trackKey == tk } ?: return@launch
            currentState = latest.copy(processedArt = fullProcessed, isArtForCurrentTrack = true)
            notifyListeners(currentState)
        }
    }

    fun refetchCurrentTrackLyrics() {
        scope.launch {
            val tk = currentTrackKey ?: return@launch
            val cur = currentState?.takeIf { it.trackKey == tk && !it.isNotebookLm } ?: return@launch
            val title = currentRawTitle.ifBlank { cur.title }
            val artist = currentRawArtist.ifBlank { cur.artist }
            val album = currentRawAlbum
            val dur = cur.durationMs
            lyricsJob?.cancel()
            lyricsFetchedDurationMs = dur
            lyricsJob = scope.launch {
                val boostedMeta = com.beatwall.lyrics.spotify.SpotifyMoodEngine.lookupCachedTrackMeta(title)
                val finalAlbum = album.ifBlank { boostedMeta?.albumName.orEmpty() }
                val finalDur = if (dur > 0L) dur else (boostedMeta?.durationMs ?: 0L)
                val lyrics = lrcClient.fetchSyncedLyrics(title, artist, finalDur, finalAlbum)
                if (tk != currentTrackKey) return@launch
                val latest = currentState?.takeIf { it.trackKey == tk } ?: return@launch
                val livePb = activeController?.playbackState
                currentState = latest.copy(
                    lyrics = lyrics,
                    showLyrics = lyrics.isNotEmpty(),
                    isFetchingLyrics = false,
                    basePositionMs = (livePb?.position ?: latest.basePositionMs).coerceAtLeast(0L),
                    lastUpdateElapsedMs = livePb?.lastPositionUpdateTime?.takeIf { it > 0L } ?: latest.lastUpdateElapsedMs,
                    playbackSpeed = livePb?.playbackSpeed?.takeIf { it > 0f } ?: latest.playbackSpeed
                )
                notifyListeners(currentState)
            }
        }
    }

    fun clearLyricsCacheAndRefetch() {
        scope.launch {
            withContext(Dispatchers.IO) { lrcClient.clearCache() }
            val tk = currentTrackKey ?: return@launch
            val cur = currentState?.takeIf { it.trackKey == tk && !it.isNotebookLm } ?: return@launch
            val title = currentRawTitle.ifBlank { cur.title }
            val artist = currentRawArtist.ifBlank { cur.artist }
            val album = currentRawAlbum
            val dur = cur.durationMs
            lyricsJob?.cancel()
            lyricsFetchedDurationMs = dur
            lyricsJob = scope.launch {
                val boostedMeta = com.beatwall.lyrics.spotify.SpotifyMoodEngine.lookupCachedTrackMeta(title)
                val finalAlbum = album.ifBlank { boostedMeta?.albumName.orEmpty() }
                val finalDur = if (dur > 0L) dur else (boostedMeta?.durationMs ?: 0L)
                val lyrics = lrcClient.fetchSyncedLyrics(title, artist, finalDur, finalAlbum)
                if (tk != currentTrackKey) return@launch
                val latest = currentState?.takeIf { it.trackKey == tk } ?: return@launch
                val livePb = activeController?.playbackState
                currentState = latest.copy(
                    lyrics = lyrics,
                    showLyrics = lyrics.isNotEmpty(),
                    isFetchingLyrics = false,
                    basePositionMs = (livePb?.position ?: latest.basePositionMs).coerceAtLeast(0L),
                    lastUpdateElapsedMs = livePb?.lastPositionUpdateTime?.takeIf { it > 0L } ?: latest.lastUpdateElapsedMs,
                    playbackSpeed = livePb?.playbackSpeed?.takeIf { it > 0f } ?: latest.playbackSpeed
                )
                notifyListeners(currentState)
            }
        }
    }

    private val quickResyncRunnable = Runnable { resyncPositionFromController(onlyIfDrifted = false) }
    private val earlyResyncRunnable = Runnable { resyncPositionFromController(onlyIfDrifted = false) }
    private val settledResyncRunnable = Runnable { resyncPositionFromController(onlyIfDrifted = false) }
    private val periodicResyncRunnable: Runnable = object : Runnable {
        override fun run() {
            // BeatWall v31.0.1 Thermal Fix: Stop 8s polling when screen is OFF (Android Auto tracks progress natively)
            if (currentState?.isPlaying == true && activeController != null && isScreenInteractive()) {
                resyncPositionFromController(onlyIfDrifted = true)
                mainHandler.postDelayed(this, 8_000L)
            }
        }
    }

    private fun scheduleEarlyPositionResync() {
        mainHandler.removeCallbacks(quickResyncRunnable)
        mainHandler.removeCallbacks(earlyResyncRunnable)
        mainHandler.removeCallbacks(settledResyncRunnable)
        mainHandler.removeCallbacks(periodicResyncRunnable)
        if (!isScreenInteractive()) return
        mainHandler.postDelayed(quickResyncRunnable, 600L)
        mainHandler.postDelayed(earlyResyncRunnable, 1800L)
        mainHandler.postDelayed(settledResyncRunnable, 4000L)
        mainHandler.postDelayed(periodicResyncRunnable, 8_000L)
    }

    private fun stopPeriodicResync() {
        mainHandler.removeCallbacks(periodicResyncRunnable)
    }

    private val pauseTimeoutRunnable = Runnable {
        lyricsJob?.cancel()
        artJob?.cancel()
        currentTrackKey = null
        artLoadedForTrackKey = null
        currentArtSignature = null
        currentState = null
        notifyListeners(null)
        artProcessor.releaseBlurPool()
    }

    fun trimMemoryCaches() {
        artProcessor.releaseBlurPool()
    }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            selectController(controllers ?: emptyList())
        }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            try { handleControllerUpdate(activeController) } catch (_: Throwable) {}
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            try { handlePlaybackStateOnly(state) } catch (_: Throwable) {}
        }

        override fun onSessionDestroyed() {
            try { refreshActiveSessions() } catch (_: Throwable) {}
        }
    }

    fun addListener(listener: Listener) {
        listeners.add(listener)
        ensureRegistered()
        listener.onTrackStateChanged(currentState)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun onListenerConnected() {
        synchronized(this) {
            ensureRegistered()
        }
        refreshActiveSessions()
    }

    fun onListenerDisconnected() {
        synchronized(this) {
            sessionsRegistered = false
        }
        mainHandler.post {
            try {
                mediaSessionManager.removeOnActiveSessionsChangedListener(sessionsChangedListener)
            } catch (_: Throwable) {}
            watchedControllers.values.forEach { (ctrl, cb) ->
                try { ctrl.unregisterCallback(cb) } catch (_: Throwable) {}
            }
            watchedControllers.clear()
            activeController?.unregisterCallback(controllerCallback)
            activeController = null
            stopPeriodicResync()
            mainHandler.removeCallbacks(quickResyncRunnable)
            mainHandler.removeCallbacks(earlyResyncRunnable)
            mainHandler.removeCallbacks(settledResyncRunnable)
        }
    }

    fun refreshActiveSessions() {
        if (!MediaListenerService.isEnabled(appContext)) return
        try {
            val list = mediaSessionManager.getActiveSessions(MediaListenerService.componentName(appContext))
            if (Looper.myLooper() == Looper.getMainLooper()) {
                selectController(list)
            } else {
                mainHandler.post { selectController(list) }
            }
        } catch (_: SecurityException) {
        }
    }

    private fun ensureRegistered() {
        if (sessionsRegistered || !MediaListenerService.isEnabled(appContext)) return
        try {
            mediaSessionManager.addOnActiveSessionsChangedListener(
                sessionsChangedListener,
                MediaListenerService.componentName(appContext),
                mainHandler
            )
            sessionsRegistered = true
            refreshActiveSessions()
        } catch (_: SecurityException) {
        }
    }

    private fun syncWatchedControllers(allowed: List<MediaController>) {
        val allowedTokens = allowed.map { it.sessionToken }.toSet()
        val stale = watchedControllers.keys.filter { it !in allowedTokens }
        for (tok in stale) {
            watchedControllers.remove(tok)?.let { (ctrl, cb) ->
                try { ctrl.unregisterCallback(cb) } catch (_: Exception) {}
            }
        }
        for (ctrl in allowed) {
            val tok = ctrl.sessionToken
            if (tok !in watchedControllers) {
                val cb = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        val code = state?.state ?: PlaybackState.STATE_NONE
                        if (isActivePlaybackState(code) &&
                            activeController?.sessionToken != tok
                        ) {
                            mainHandler.post { refreshActiveSessions() }
                        }
                    }
                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        val code = ctrl.playbackState?.state ?: PlaybackState.STATE_NONE
                        if (isActivePlaybackState(code) &&
                            activeController?.sessionToken != tok
                        ) {
                            mainHandler.post { refreshActiveSessions() }
                        }
                    }
                }
                try {
                    ctrl.registerCallback(cb, mainHandler)
                    watchedControllers[tok] = ctrl to cb
                } catch (_: Exception) {}
            }
        }
    }

    private fun selectController(controllers: List<MediaController>) {
        val allowed = controllers.filter { isAllowedSession(it) }
        syncWatchedControllers(allowed)
        val playing = allowed.firstOrNull {
            isActivePlaybackState(it.playbackState?.state ?: PlaybackState.STATE_NONE)
        }
        val chosen = playing ?: if (currentState != null) {
            allowed.firstOrNull { it.sessionToken == activeController?.sessionToken }
        } else {
            // Never resurrect a paused session when already in Circadian Idle;
            // still keep the first allowed controller attached only to listen for STATE_PLAYING.
            allowed.firstOrNull()
        }

        if (chosen?.sessionToken == activeController?.sessionToken) {
            if (chosen != null) handleControllerUpdate(chosen)
            return
        }

        activeController?.unregisterCallback(controllerCallback)
        activeController = chosen

        if (chosen == null) {
            mainHandler.removeCallbacks(pauseTimeoutRunnable)
            mainHandler.removeCallbacks(quickResyncRunnable)
            mainHandler.removeCallbacks(earlyResyncRunnable)
            mainHandler.removeCallbacks(settledResyncRunnable)
            stopPeriodicResync()
            currentTrackKey = null
            artLoadedForTrackKey = null
            currentArtSignature = null
            currentState = null
            notifyListeners(null)
            return
        }

        chosen.registerCallback(controllerCallback, mainHandler)
        handleControllerUpdate(chosen)
    }

    private fun handlePlaybackStateOnly(pb: PlaybackState?) {
        val controller = activeController ?: return
        val stateCode = pb?.state ?: PlaybackState.STATE_NONE
        val isPlaying = isActivePlaybackState(stateCode)

        if (isPlaying) {
            mainHandler.removeCallbacks(pauseTimeoutRunnable)
            if (stateCode == PlaybackState.STATE_BUFFERING || stateCode == PlaybackState.STATE_CONNECTING) {
                scheduleEarlyPositionResync()
            } else {
                mainHandler.removeCallbacks(quickResyncRunnable)
                mainHandler.removeCallbacks(earlyResyncRunnable)
                mainHandler.removeCallbacks(settledResyncRunnable)
                mainHandler.removeCallbacks(periodicResyncRunnable)
                if (isScreenInteractive()) {
                    mainHandler.postDelayed(periodicResyncRunnable, 8_000L)
                }
            }
        } else if (stateCode == PlaybackState.STATE_PAUSED) {
            stopPeriodicResync()
            if (currentState == null) {
                // Already in Circadian Idle; never resurrect paused track
                return
            }
            mainHandler.removeCallbacks(pauseTimeoutRunnable)
            mainHandler.postDelayed(pauseTimeoutRunnable, pauseGraceMs)
        } else if (stateCode == PlaybackState.STATE_STOPPED || stateCode == PlaybackState.STATE_NONE) {
            stopPeriodicResync()
            mainHandler.removeCallbacks(pauseTimeoutRunnable)
            currentTrackKey = null
            artLoadedForTrackKey = null
            currentArtSignature = null
            currentState = null
            notifyListeners(null)
            return
        }

        val existing = currentState
        if (existing == null) {
            handleControllerUpdate(controller)
            return
        }

        val nowPlaying = isActivePlaybackState(stateCode)
        val nextPausedSince = when {
            nowPlaying -> 0L
            existing.pausedSinceMs > 0L -> existing.pausedSinceMs
            else -> SystemClock.elapsedRealtime()
        }
        val updated = existing.copy(
            isPlaying = nowPlaying,
            pausedSinceMs = nextPausedSince,
            showLyrics = existing.lyrics.isNotEmpty() &&
                (stateCode == PlaybackState.STATE_PLAYING || stateCode == PlaybackState.STATE_BUFFERING || stateCode == PlaybackState.STATE_PAUSED),
            basePositionMs = (pb?.position ?: existing.basePositionMs).coerceAtLeast(0L),
            lastUpdateElapsedMs = pb?.lastPositionUpdateTime?.takeIf { it > 0L }
                ?: SystemClock.elapsedRealtime(),
            playbackSpeed = pb?.playbackSpeed?.takeIf { it > 0f } ?: 1.0f
        )
        currentState = updated
        notifyListeners(updated)
    }

    private fun handleControllerUpdate(controller: MediaController?) {
        if (controller == null) return
        val meta = controller.metadata ?: return
        val pb = controller.playbackState
        val stateCode = pb?.state ?: PlaybackState.STATE_NONE

        if (stateCode == PlaybackState.STATE_STOPPED || stateCode == PlaybackState.STATE_NONE) {
            mainHandler.removeCallbacks(pauseTimeoutRunnable)
            currentTrackKey = null
            artLoadedForTrackKey = null
            currentArtSignature = null
            currentState = null
            notifyListeners(null)
            return
        }

        val isPlaying = isActivePlaybackState(stateCode)
        if (!isPlaying && currentState == null) {
            // In Circadian Idle and track is paused: ignore completely until Play is pressed
            return
        }

        if (isPlaying) {
            lastActivePlayMs = System.currentTimeMillis()
            mainHandler.removeCallbacks(pauseTimeoutRunnable)
        } else if (stateCode == PlaybackState.STATE_PAUSED) {
            mainHandler.removeCallbacks(pauseTimeoutRunnable)
            mainHandler.postDelayed(pauseTimeoutRunnable, pauseGraceMs)
        }

        val rawTitle = meta.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: return
        val rawArtist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        val rawAlbum = meta.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        val durationMs = meta.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0L)
        val pkg = controller.packageName
        val trackKey = "$pkg|$rawArtist|$rawTitle"

        val rawCover: Bitmap? = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val artUri: String? = meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: meta.getString(MediaMetadata.METADATA_KEY_ART_URI)

        val validRawCover = rawCover?.takeUnless { isSpotifyTargetPlaceholder(it) }
        val artSig = "$trackKey|${validRawCover != null}|${artUri ?: ""}"

        if (trackKey == currentTrackKey && currentState != null) {
            val prevDur = currentState?.durationMs ?: 0L
            if (durationMs > 0L && prevDur != durationMs) {
                currentState = currentState?.copy(durationMs = durationMs)
                if (lyricsFetchedDurationMs <= 0L && currentState?.isNotebookLm != true && isScreenInteractive()) {
                    val tk = trackKey
                    lyricsJob?.cancel()
                    lyricsFetchedDurationMs = durationMs
                    lyricsJob = scope.launch {
                        val reparsed = lrcClient.fetchSyncedLyrics(rawTitle, rawArtist, durationMs, rawAlbum)
                        if (tk != currentTrackKey) return@launch
                        val cur = currentState?.takeIf { it.trackKey == tk } ?: return@launch
                        val livePb = activeController?.playbackState
                        currentState = cur.copy(
                            lyrics = reparsed,
                            showLyrics = reparsed.isNotEmpty(),
                            isFetchingLyrics = false,
                            basePositionMs = (livePb?.position ?: cur.basePositionMs).coerceAtLeast(0L),
                            lastUpdateElapsedMs = livePb?.lastPositionUpdateTime?.takeIf { it > 0L } ?: cur.lastUpdateElapsedMs,
                            playbackSpeed = livePb?.playbackSpeed?.takeIf { it > 0f } ?: cur.playbackSpeed
                        )
                        notifyListeners(currentState)
                    }
                }
            }
            if (artLoadedForTrackKey == trackKey || artSig == currentArtSignature) {
                handlePlaybackStateOnly(pb)
                return
            }
        }

        val isNewTrack = trackKey != currentTrackKey
        val outgoingState = if (isNewTrack) currentState else null
        currentTrackKey = trackKey
        currentArtSignature = artSig
        if (isNewTrack) {
            artLoadedForTrackKey = null
            pendingYouTubeArt = null
            lyricsFetchedDurationMs = -1L
            currentRawTitle = rawTitle
            currentRawArtist = rawArtist
            currentRawAlbum = rawAlbum
        }

        val clean = TitleSanitizer.clean(rawTitle, rawArtist)
        val basePos = (pb?.position ?: 0L).coerceAtLeast(0L)
        val updateElapsed = pb?.lastPositionUpdateTime?.takeIf { it > 0L }
            ?: SystemClock.elapsedRealtime()
        val speed = pb?.playbackSpeed?.takeIf { it > 0f } ?: 1.0f

        val isNotebook = pkg == notebookLmPkg || pkg in browserAudioPkgs

        if (isNewTrack) {
            scheduleEarlyPositionResync()
            if (pkg != youtubePkg) {
                currentState = ActiveTrackState(
                    trackKey = trackKey,
                    packageName = pkg,
                    title = clean.title,
                    artist = if (isNotebook) clean.artist.ifBlank { "NotebookLM • Audio Overview" } else clean.artist,
                    durationMs = durationMs,
                    processedArt = if (isNotebook) artProcessor.processNotebookStudioFallback(clean.title) else if (currentState?.isNotebookLm == true) null else currentState?.processedArt,
                    lyrics = emptyList(),
                    isPlaying = isActivePlaybackState(stateCode),
                    showLyrics = false,
                    basePositionMs = basePos,
                    lastUpdateElapsedMs = updateElapsed,
                    playbackSpeed = speed,
                    isNotebookLm = isNotebook,
                    isFetchingLyrics = !isNotebook && isScreenInteractive(),
                    isArtForCurrentTrack = isNotebook
                )
                notifyListeners(currentState)
            }

            lyricsJob?.cancel()
            if (isNotebook || !isScreenInteractive()) {
                com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(
                    appContext,
                    "LYRICS_SKIP",
                    "title='${clean.title.take(36)}' reason=${if (isNotebook) "notebookLm" else "screenOff"}",
                    channel = com.beatwall.lyrics.spotify.DiagChannel.LYRICS
                )
            } else {
            val cachedSpotifyMeta = com.beatwall.lyrics.spotify.SpotifyMoodEngine.lookupCachedTrackMeta(clean.title)
                ?: com.beatwall.lyrics.spotify.SpotifyMoodEngine.lookupCachedTrackMeta(rawTitle)
            val preKnownDur = if (durationMs > 0L) durationMs else (cachedSpotifyMeta?.durationMs ?: 0L)
            val preKnownAlbum = rawAlbum.ifBlank { cachedSpotifyMeta?.albumName.orEmpty() }
            lyricsFetchedDurationMs = preKnownDur
            lyricsJob = scope.launch {
                if (preKnownDur <= 0L) delay(350L)
                if (trackKey != currentTrackKey) return@launch
                val effDur = currentState?.takeIf { it.trackKey == trackKey }?.durationMs?.takeIf { it > 0L } ?: preKnownDur
                val effAlbum = currentRawAlbum.ifBlank { preKnownAlbum }
                lyricsFetchedDurationMs = effDur
                val fetchStartMs = SystemClock.elapsedRealtime()
                val lyrics = lrcClient.fetchSyncedLyrics(rawTitle, rawArtist, effDur, effAlbum)
                val fetchDtMs = (SystemClock.elapsedRealtime() - fetchStartMs).coerceAtLeast(0L)
                if (trackKey != currentTrackKey) return@launch
                if (pkg == youtubePkg && lyrics.isEmpty()) return@launch

                val latest = currentState?.takeIf { it.trackKey == trackKey } ?: ActiveTrackState(
                    trackKey = trackKey,
                    packageName = pkg,
                    title = clean.title,
                    artist = clean.artist,
                    durationMs = durationMs,
                    processedArt = pendingYouTubeArt?.takeIf { it.first == trackKey }?.second ?: currentState?.processedArt,
                    lyrics = emptyList(),
                    isPlaying = isActivePlaybackState(stateCode),
                    showLyrics = false,
                    basePositionMs = basePos,
                    lastUpdateElapsedMs = updateElapsed,
                    playbackSpeed = speed
                )
                val livePb = activeController?.playbackState
                val syncedPos = (livePb?.position ?: latest.basePositionMs).coerceAtLeast(0L)
                val syncedElapsed = livePb?.lastPositionUpdateTime?.takeIf { it > 0L } ?: latest.lastUpdateElapsedMs
                val syncedSpeed = livePb?.playbackSpeed?.takeIf { it > 0f } ?: latest.playbackSpeed
                currentState = latest.copy(
                    lyrics = lyrics,
                    showLyrics = lyrics.isNotEmpty(),
                    isFetchingLyrics = false,
                    basePositionMs = syncedPos,
                    lastUpdateElapsedMs = syncedElapsed,
                    playbackSpeed = syncedSpeed
                )
                com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(
                    appContext,
                    "LYRICS_DONE",
                    "title='${clean.title.take(36)}' artist='${clean.artist.take(26)}' lines=${lyrics.size} synced=${lyrics.any { it.timeMs > 0L }} dt=${fetchDtMs}ms",
                    channel = com.beatwall.lyrics.spotify.DiagChannel.LYRICS
                )
                notifyListeners(currentState)
                // BeatWall v31.1 — Predictively pre-fetch next 2 tracks only on unmetered/Wi-Fi so slow mobile data stays free for Spotify
                if (isOnUnmeteredWifi()) scope.launch {
                    try {
                        val (_, qItems) = com.beatwall.lyrics.spotify.SpotifyMoodEngine.getActiveQueueSnapshot(appContext)
                        val curIdx = qItems.indexOfFirst {
                            it.title.equals(rawTitle, ignoreCase = true) || it.title.equals(clean.title, ignoreCase = true)
                        }
                        val nextTwo = if (curIdx >= 0) qItems.drop(curIdx + 1).take(2) else emptyList()
                        for ((idx, nxt) in nextTwo.withIndex()) {
                            if (trackKey != currentTrackKey) break
                            val nxtMeta = com.beatwall.lyrics.spotify.SpotifyMoodEngine.lookupCachedTrackMeta(nxt.title)
                            lrcClient.prefetchTrack(nxt.title, nxt.artist, nxtMeta?.durationMs ?: 0L, nxtMeta?.albumName.orEmpty())
                            if (idx == 0) {
                                withContext(Dispatchers.IO) {
                                    fetchItunesArtworkCached(nxt.title, nxt.artist)
                                }
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }
            }
        }

        // NotebookLM always uses its curated dual-wave studio artwork (never overwrite with browser favicons)
        artJob?.cancel()
        if (isNotebook) {
            artLoadedForTrackKey = trackKey
            return
        }
        // Prefer ART_URI -> validRawCover -> iTunes HD Cover Search fallback
        artJob = scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                val fromUri = loadBitmapFromUriCached(artUri)?.takeUnless { isSpotifyTargetPlaceholder(it) }
                fromUri ?: validRawCover ?: if (isNotebook) null else fetchItunesArtworkCached(clean.title, clean.artist)
            }
            if (bmp == null) {
                if (isNewTrack && !isNotebook && trackKey == currentTrackKey && currentState?.trackKey == trackKey) {
                    currentState = currentState?.copy(processedArt = null)
                    notifyListeners(currentState)
                }
                return@launch
            }

            if (trackKey != currentTrackKey) return@launch

            val activeMood = com.beatwall.lyrics.spotify.MoodPreset.fromId(
                com.beatwall.lyrics.spotify.SpotifyPrefsStore.getActiveMoodId(appContext)
            )
            val artistGenres = com.beatwall.lyrics.spotify.SpotifyMoodEngine.lookupCachedGenres(clean.title)
            val lightOnly = !isScreenInteractive()
            val processed = withContext(Dispatchers.Default) {
                artProcessor.process(bmp, activeMood, artistGenres, lightOnly = lightOnly)
            }
            if (trackKey != currentTrackKey) return@launch
            if (pkg == youtubePkg && (currentState?.trackKey != trackKey)) {
                pendingYouTubeArt = trackKey to processed
                return@launch
            }

            artLoadedForTrackKey = trackKey
            val baseCur = currentState ?: ActiveTrackState(
                trackKey = trackKey,
                packageName = pkg,
                title = clean.title,
                artist = clean.artist,
                durationMs = durationMs,
                processedArt = null,
                lyrics = emptyList(),
                isPlaying = isActivePlaybackState(stateCode),
                showLyrics = false,
                basePositionMs = basePos,
                lastUpdateElapsedMs = updateElapsed,
                playbackSpeed = speed
            )
            val livePb = activeController?.playbackState
            val liveCode = livePb?.state
            val syncedPlaying = if (liveCode != null) liveCode == PlaybackState.STATE_PLAYING else baseCur.isPlaying
            val syncedPos = (livePb?.position ?: baseCur.basePositionMs).coerceAtLeast(0L)
            val syncedElapsed = livePb?.lastPositionUpdateTime?.takeIf { it > 0L } ?: baseCur.lastUpdateElapsedMs
            val syncedSpeed = livePb?.playbackSpeed?.takeIf { it > 0f } ?: baseCur.playbackSpeed
            currentState = baseCur.copy(
                processedArt = processed,
                isArtForCurrentTrack = true,
                isPlaying = syncedPlaying,
                basePositionMs = syncedPos,
                lastUpdateElapsedMs = syncedElapsed,
                playbackSpeed = syncedSpeed
            )
            notifyListeners(currentState)
        }
    }

    /**
     * Detects Spotify's generic pure-grayscale concentric target placeholder icon.
     */
    private fun isSpotifyTargetPlaceholder(bmp: Bitmap): Boolean {
        return try {
            val w = bmp.width
            val h = bmp.height
            if (w < 16 || h < 16) return false
            var grayCount = 0
            for (sy in 0 until 5) {
                for (sx in 0 until 5) {
                    val px = bmp.getPixel((w * (sx + 1)) / 6, (h * (sy + 1)) / 6)
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    if (maxOf(abs(r - g), abs(g - b), abs(r - b)) < 10) {
                        grayCount++
                    }
                }
            }
            val center = bmp.getPixel(w / 2, h / 2)
            val cMax = maxOf(Color.red(center), Color.green(center), Color.blue(center))
            val cMin = minOf(Color.red(center), Color.green(center), Color.blue(center))
            // Also require uniform dark-grey corners so real B&W album covers (Folklore, 21, Revolver) aren't rejected
            val c1 = Color.red(bmp.getPixel(w / 10, h / 10))
            val c2 = Color.red(bmp.getPixel((w * 9) / 10, h / 10))
            val c3 = Color.red(bmp.getPixel(w / 10, (h * 9) / 10))
            val c4 = Color.red(bmp.getPixel((w * 9) / 10, (h * 9) / 10))
            val cornerMax = maxOf(c1, c2, c3, c4)
            val cornerMin = minOf(c1, c2, c3, c4)
            grayCount >= 24 && (cMax - cMin) < 10 && cornerMax < 75 && (cornerMax - cornerMin) < 12
        } catch (_: Exception) {
            false
        }
    }

    private fun fetchItunesArtworkCached(title: String, artist: String): Bitmap? {
        if (title.isBlank()) return null
        val cacheKey = sha256("itunes|$artist|$title")
        val cached = File(artCacheDir, "$cacheKey.jpg")
        if (cached.exists()) {
            cached.setLastModified(System.currentTimeMillis())
            BitmapFactory.decodeFile(cached.absolutePath)?.let { return it }
        }
        var conn: HttpURLConnection? = null
        return try {
            val q = URLEncoder.encode("$title $artist".trim(), "UTF-8")
            val url = URL("https://itunes.apple.com/search?term=$q&entity=song&limit=1")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val results = JSONObject(body).optJSONArray("results") ?: return null
            if (results.length() == 0) return null
            val art100 = results.getJSONObject(0).optString("artworkUrl100")
            if (art100.isBlank()) return null
            val art600 = art100.replace("100x100bb", "600x600bb")
            val bmp = loadBitmapFromUriCached(art600) ?: return null
            trimArtCacheIfNeeded()
            FileOutputStream(cached).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            bmp
        } catch (_: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun loadBitmapFromUriCached(uriStr: String?): Bitmap? {
        if (uriStr.isNullOrBlank()) return null
        val key = sha256(uriStr)
        val cached = File(artCacheDir, "$key.jpg")
        if (cached.exists()) {
            cached.setLastModified(System.currentTimeMillis())
            BitmapFactory.decodeFile(cached.absolutePath)?.let { return it }
        }

        return try {
            val rawBytes = if (uriStr.startsWith("http://") || uriStr.startsWith("https://")) {
                var conn: HttpURLConnection? = null
                try {
                    conn = (URL(uriStr).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 3000
                        readTimeout = 3000
                    }
                    conn.inputStream.use { it.readBytes() }
                } finally {
                    try { conn?.disconnect() } catch (_: Exception) {}
                }
            } else {
                appContext.contentResolver.openInputStream(Uri.parse(uriStr))?.use { it.readBytes() }
            } ?: return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            var inSample = 1
            while (bounds.outWidth / (inSample * 2) >= 720 &&
                bounds.outHeight / (inSample * 2) >= 720
            ) {
                inSample *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = inSample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts) ?: return null

            trimArtCacheIfNeeded()
            FileOutputStream(cached).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            bmp
        } catch (_: Exception) {
            null
        }
    }

    private fun trimArtCacheIfNeeded() {
        val files = artCacheDir.listFiles() ?: return
        if (files.size <= maxArtCacheFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxArtCacheFiles)
            .forEach { it.delete() }
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private var lastWidgetTrackSig: String = ""
    private var fullListenRecordedTrackKey: String? = null
    private var lastObservedPlayKey = ""
    private var lastObservedPlayArtist = ""
    private var lastObservedPlayPosMs = 0L
    private var lastObservedPlayDurMs = 0L
    private var lastObservedTrackStartElapsedMs = 0L
    private var lastObservedPausedAtMs = 0L
    private var accumulatedPausedMs = 0L

    private fun notifyListeners(state: ActiveTrackState?) {
        val wTitle = if (state != null && state.isPlaying && !state.isNotebookLm) state.title.trim() else ""
        val wArtist = if (state != null && state.isPlaying && !state.isNotebookLm) state.artist.trim() else ""
        val wPlaying = state != null && state.isPlaying && wTitle.isNotBlank()
        val wAccent = if (wPlaying) (state?.processedArt?.lyricAccentColor ?: 0) else 0
        val wSig = "$wPlaying|$wTitle|$wArtist|$wAccent"
        if (wSig != lastWidgetTrackSig) {
            lastWidgetTrackSig = wSig
            com.beatwall.lyrics.spotify.SpotifyPrefsStore.setNowPlayingWidgetInfo(appContext, wTitle, wPlaying, wAccent, wArtist)
            if (isScreenInteractive()) {
                try {
                    com.beatwall.lyrics.spotify.MoodDialWidgetProvider.refreshAllWidgets(appContext)
                } catch (_: Throwable) {
                }
            }
        }
        // BeatWall v31.0: 5-Tier Real-Play Listening Brain (Phone + Buds2 Pro + Android Auto)
        // - Unplayed queued tracks: 0 cooldown (never burned)
        // - Listened >= 45% (or >= 60s): Silent Like -> soft artist boost + short 3-day breather
        // - Fast-skipped (< 25s): 7-day track cooldown + quick-skip steering
        if (state != null && !state.isPlaying && !state.isNotebookLm && state.trackKey == lastObservedPlayKey) {
            if (lastObservedPausedAtMs == 0L) {
                lastObservedPausedAtMs = SystemClock.elapsedRealtime()
            }
        }
        if (state != null && state.isPlaying && !state.isNotebookLm) {
            val nowElapsed = SystemClock.elapsedRealtime()
            if (lastObservedPausedAtMs > 0L) {
                accumulatedPausedMs += (nowElapsed - lastObservedPausedAtMs).coerceAtLeast(0L)
                lastObservedPausedAtMs = 0L
            }
            val prevKey = lastObservedPlayKey
            val prevArtist = lastObservedPlayArtist
            if (prevKey.isNotBlank() && prevKey != state.trackKey) {
                val realElapsedMs = if (lastObservedTrackStartElapsedMs > 0L) {
                    (nowElapsed - lastObservedTrackStartElapsedMs - accumulatedPausedMs).coerceAtLeast(0L)
                } else {
                    lastObservedPlayPosMs
                }
                val effectiveListenMs = maxOf(lastObservedPlayPosMs, realElapsedMs)
                val prevTitle = prevKey.substringAfterLast("|").trim()
                val prevPkg = prevKey.substringBefore("|").trim()
                if (prevArtist.isNotBlank() && lastObservedPlayDurMs >= 45_000L &&
                    prevKey != fullListenRecordedTrackKey
                ) {
                    if (effectiveListenMs in 2_500L..25_000L) {
                        com.beatwall.lyrics.spotify.SpotifyPrefsStore.recordQuickSkipArtist(appContext, prevArtist)
                        com.beatwall.lyrics.spotify.SpotifyMoodEngine.recordActuallyPlayedTrack(
                            appContext, prevTitle, prevArtist, isSilentLike = false
                        )
                        com.beatwall.lyrics.spotify.SpotifyMoodEngine.onShortSkipCheckPivot(
                            appContext, prevTitle, prevArtist, prevPkg
                        )
                    } else if (effectiveListenMs >= (lastObservedPlayDurMs * 45L) / 100L || effectiveListenMs >= 60_000L) {
                        fullListenRecordedTrackKey = prevKey
                        com.beatwall.lyrics.spotify.SpotifyPrefsStore.recordFullListenArtist(appContext, prevArtist)
                        com.beatwall.lyrics.spotify.SpotifyMoodEngine.recordActuallyPlayedTrack(
                            appContext, prevTitle, prevArtist, isSilentLike = true
                        )
                    } else if (effectiveListenMs > 25_000L) {
                        com.beatwall.lyrics.spotify.SpotifyMoodEngine.recordActuallyPlayedTrack(
                            appContext, prevTitle, prevArtist, isSilentLike = false
                        )
                    }
                }
                lastObservedTrackStartElapsedMs = nowElapsed
                accumulatedPausedMs = 0L
                lastObservedPausedAtMs = 0L
                // BeatWall v31.0: Rolling Endless Auto-Refill check on Spotify track change
                com.beatwall.lyrics.spotify.SpotifyMoodEngine.onTrackChangedCheckAutoRefill(
                    appContext,
                    state.title,
                    state.artist,
                    state.packageName
                )
            } else if (lastObservedTrackStartElapsedMs == 0L) {
                lastObservedTrackStartElapsedMs = nowElapsed
            }
            lastObservedPlayKey = state.trackKey
            lastObservedPlayArtist = state.artist
            lastObservedPlayPosMs = state.currentPositionMs()
            lastObservedPlayDurMs = state.durationMs
        }
        if (state != null && state.isPlaying && !state.isNotebookLm &&
            state.artist.isNotBlank() && state.durationMs >= 60_000L &&
            state.trackKey != fullListenRecordedTrackKey &&
            (state.progressFraction() >= 0.45f || state.currentPositionMs() >= 60_000L)
        ) {
            fullListenRecordedTrackKey = state.trackKey
            com.beatwall.lyrics.spotify.SpotifyPrefsStore.recordFullListenArtist(appContext, state.artist)
            com.beatwall.lyrics.spotify.SpotifyMoodEngine.recordActuallyPlayedTrack(
                appContext, state.title, state.artist, isSilentLike = true
            )
            val activeMood = com.beatwall.lyrics.spotify.SpotifyPrefsStore.getActiveMoodId(appContext)
            val activePreset = com.beatwall.lyrics.spotify.MoodPreset.fromId(activeMood)
            if (activePreset != com.beatwall.lyrics.spotify.MoodPreset.AUTO_PILOT &&
                com.beatwall.lyrics.spotify.MoodDialMatrix.doesTrackMatchMood(activePreset, state.title, state.artist, "")
            ) {
                com.beatwall.lyrics.spotify.SpotifyPrefsStore.recordArtistForMood(appContext, activeMood, state.artist)
            }
        }
        if (state != null && state.isPlaying && state.title.isNotBlank() && state.currentPositionMs() >= 20_000L) {
            com.beatwall.lyrics.spotify.SpotifyPrefsStore.setLastPlayerPackage(appContext, state.packageName)
            ListeningPulseStore.recordTrackPlay(
                appContext,
                state.title,
                state.artist,
                state.packageName,
                state.durationMs,
                state.isNotebookLm
            )
        }
        listeners.toList().forEach { it.onTrackStateChanged(state) }
    }

    companion object {
        @Volatile private var instance: MediaSessionTracker? = null

        fun getInstance(context: Context): MediaSessionTracker {
            return instance ?: synchronized(this) {
                instance ?: MediaSessionTracker(context.applicationContext).also { instance = it }
            }
        }
    }

    private fun isOnUnmeteredWifi(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (_: Throwable) {
            true
        }
    }
}
