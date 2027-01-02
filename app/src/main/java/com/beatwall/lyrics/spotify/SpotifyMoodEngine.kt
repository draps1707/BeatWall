package com.beatwall.lyrics.spotify

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.session.MediaControllerCompat
import android.view.KeyEvent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.Job
import android.net.Uri
import android.util.LruCache
import android.provider.MediaStore
import com.beatwall.lyrics.MediaListenerService
import com.beatwall.lyrics.MediaSessionTracker
import kotlin.random.Random
import android.content.ClipData
import android.content.ClipboardManager
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class SpotifyTrackCandidate(
    val id: String,
    val uri: String,
    val name: String,
    val albumName: String,
    val primaryArtistId: String,
    val primaryArtistName: String,
    val popularity: Int,
    val durationMs: Long
)

data class CachedTrackMeta(
    val albumName: String,
    val durationMs: Long,
    val primaryArtistId: String = "",
    val genres: Set<String> = emptySet()
)

data class QueueTrackItem(
    val uri: String,
    val title: String,
    val artist: String
)

data class MoodLaunchResult(
    val success: Boolean,
    val message: String,
    val dnaSummary: String = "",
    val trackCount: Int = 0
)

object SpotifyMoodEngine {

    private const val PLAYLIST_NAME = "BeatWall MoodDial"
    private const val TARGET_TRACKS_NORMAL = 28
    private const val TARGET_TRACKS_SLEEP = 8
    private const val PKG_SPOTIFY = "com.spotify.music"
    private const val AUTO_REFILL_COUNT = 12
    private const val AUTO_REFILL_COOLDOWN_MS = 5L * 60L * 1000L

    @Volatile var onActiveQueueChanged: ((String, List<QueueTrackItem>) -> Unit)? = null
    @Volatile private var activeQueueLabel: String = "Up Next"
    @Volatile private var activeQueueItems: List<QueueTrackItem> = emptyList()
    @Volatile private var activeQueueBackedByPlaylist: Boolean = true
    @Volatile private var activeCustomRefillQuery: String? = null
    @Volatile private var lastPreWarmAttemptAtMs: Long = 0L
    @Volatile private var lastQueuePublishedAtMs: Long = 0L
    @Volatile private var lastAutoRefillMs: Long = 0L
    private val isAutoRefilling = AtomicBoolean(false)
    private val activeRolls = AtomicInteger(0)
    @Volatile private var lastRollStartedAtMs: Long = 0L
    private val launchGeneration = AtomicLong(0L)
    @Volatile private var appCtxRef: Context? = null

    /** Shared guard preventing BluetoothMoodReceiver and BeatWallAutoMediaService from double-rolling on car start. */
    fun isRollInFlightOrRecent(windowMs: Long = 15_000L): Boolean {
        if (activeRolls.get() > 0) return true
        val last = lastRollStartedAtMs
        return last > 0L && (System.currentTimeMillis() - last) < windowMs
    }
    private val recentShortSkipTimesAndIds = ArrayDeque<Pair<Long, String>>()
    @Volatile private var lastSkipPivotMs: Long = 0L
    private val isPivoting = AtomicBoolean(false)
    @Volatile private var lastKnownPhoneDeviceId: String? = null
    @Volatile private var pendingBgWakeContextUri: String = ""
    @Volatile private var pendingBgWakeAtMs: Long = 0L
    @Volatile private var pendingWeakSignalRetryAtMs: Long = 0L
    @Volatile private var pendingWeakSignalPreset: MoodPreset = MoodPreset.AUTO_PILOT
    @Volatile private var activeNetCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var netRecoveryTimeoutJob: Job? = null
    private val netRecoveryAttempts = AtomicInteger(0)
    @Volatile private var netRecoveryWindowStartMs: Long = 0L
    private val netCallbackLock = Any()

    fun hasPendingWeakSignalRetry(maxAgeMs: Long = 90_000L): Boolean {
        val ts = pendingWeakSignalRetryAtMs
        return ts > 0L && (System.currentTimeMillis() - ts) in 0L..maxAgeMs
    }

    fun clearPendingWeakSignalRetry(context: Context? = null, resetAttempts: Boolean = false) {
        pendingWeakSignalRetryAtMs = 0L
        if (resetAttempts) {
            netRecoveryAttempts.set(0)
            netRecoveryWindowStartMs = 0L
        }
        cancelNetworkRecoveryWatcher(context ?: appCtxRef)
    }

    private fun cancelNetworkRecoveryWatcher(context: Context?) {
        synchronized(netCallbackLock) {
            netRecoveryTimeoutJob?.cancel()
            netRecoveryTimeoutJob = null
            val cb = activeNetCallback
            activeNetCallback = null
            if (cb != null && context != null) {
                try {
                    val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    cm?.unregisterNetworkCallback(cb)
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * BeatWall v31.7.12 — True ConnectivityManager Network-Ready Auto-Recovery Watcher.
     * Survives driveway Wi-Fi -> 5G + Wireless Android Auto handovers cleanly: waits up to 90s for
     * Android to confirm NET_CAPABILITY_VALIDATED, then auto-rolls the pending mood once without a tap.
     */
    private fun armNetworkRecoveryRetry(context: Context, preset: MoodPreset) {
        val appCtx = context.applicationContext
        appCtxRef = appCtx
        val nowMs = System.currentTimeMillis()
        if (nowMs - netRecoveryWindowStartMs > 120_000L) {
            netRecoveryWindowStartMs = nowMs
            netRecoveryAttempts.set(0)
        }
        val attemptNum = netRecoveryAttempts.incrementAndGet()
        if (attemptNum > 3) {
            cancelNetworkRecoveryWatcher(appCtx)
            pendingWeakSignalRetryAtMs = 0L
            DriveDiagnosticsLog.record(
                appCtx,
                "NET_RECOVERY",
                "Cap reached (3 retries in 2m) — pausing auto-retry",
                channel = DiagChannel.DRIVE
            )
            return
        }
        pendingWeakSignalRetryAtMs = nowMs
        pendingWeakSignalPreset = preset
        lastRollStartedAtMs = 0L

        cancelNetworkRecoveryWatcher(appCtx)
        val cm = try {
            appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        } catch (_: Throwable) {
            null
        } ?: return

        val failedNetHandle = try { cm.activeNetwork?.networkHandle ?: 0L } catch (_: Throwable) { 0L }
        val fired = AtomicBoolean(false)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (!validated) return
                if (!fired.compareAndSet(false, true)) return
                val sameDyingNet = (failedNetHandle != 0L && network.networkHandle == failedNetHandle)
                cancelNetworkRecoveryWatcher(appCtx)
                appIoScope.launch {
                    // New network (Wi-Fi -> 5G switch) fires fast in 1.4s; same network waits 4.5s to avoid dying-Wi-Fi spin
                    delay(if (sameDyingNet) 4_500L else 1_400L)
                    if (!hasPendingWeakSignalRetry(95_000L)) return@launch
                    val am = try {
                        appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    } catch (_: Throwable) {
                        null
                    }
                    if (am != null) {
                        val mode = am.mode
                        if (mode == AudioManager.MODE_IN_CALL ||
                            mode == AudioManager.MODE_IN_COMMUNICATION ||
                            mode == AudioManager.MODE_RINGTONE
                        ) {
                            return@launch
                        }
                        if (am.isMusicActive) {
                            clearPendingWeakSignalRetry(appCtx)
                            return@launch
                        }
                    }
                    if (isRollInFlightOrRecent(10_000L)) return@launch
                    val targetPreset = pendingWeakSignalPreset
                    clearPendingWeakSignalRetry(appCtx)
                    DriveDiagnosticsLog.record(
                        appCtx,
                        "NET_RECOVERY",
                        "Validated 5G/Wi-Fi restored — auto-rolling ${targetPreset.shortLabel}",
                        flushNow = true,
                        channel = DiagChannel.DRIVE
                    )
                    triggerMood(appCtx, targetPreset)
                }
            }
        }
        synchronized(netCallbackLock) {
            try {
                cm.registerDefaultNetworkCallback(cb)
                activeNetCallback = cb
                netRecoveryTimeoutJob = appIoScope.launch {
                    delay(90_000L)
                    cancelNetworkRecoveryWatcher(appCtx)
                }
            } catch (_: Throwable) {
                activeNetCallback = null
            }
        }
    }

    fun hasPendingBgWake(maxAgeMs: Long = 90_000L): Boolean {
        val uri = pendingBgWakeContextUri
        val ts = pendingBgWakeAtMs
        return uri.isNotBlank() && ts > 0L && (System.currentTimeMillis() - ts) in 0L..maxAgeMs
    }

    fun isTrackInActiveQueue(context: Context, title: String?): Boolean {
        val t = title?.trim()?.lowercase(Locale.US).orEmpty()
        if (t.isBlank()) return false
        val items = if (activeQueueItems.isNotEmpty()) activeQueueItems else getActiveQueueSnapshot(context).second
        if (items.isEmpty()) return false
        return items.any {
            val q = it.title.trim().lowercase(Locale.US)
            q == t || (q.length >= 6 && t.length >= 6 && (q.startsWith(t) || t.startsWith(q)))
        }
    }

    suspend fun completePendingBgWakeOnCarConnect(context: Context): Boolean = withContext(Dispatchers.IO) {
        val uri = synchronized(this@SpotifyMoodEngine) {
            val u = pendingBgWakeContextUri
            val ts = pendingBgWakeAtMs
            if (u.isBlank() || ts <= 0L || (System.currentTimeMillis() - ts) > 90_000L) {
                ""
            } else {
                pendingBgWakeContextUri = ""
                pendingBgWakeAtMs = 0L
                u
            }
        }
        if (uri.isBlank()) {
            return@withContext false
        }
        var ok = false
        var switched = false
        if (isQuotaExceededCooldown(context)) {
            ok = wakeSpotifyViaMediaBrowser(context, uri, null)
            switched = ok
        } else {
            val token = SpotifyAuthManager.getValidAccessToken(context) ?: return@withContext false
            for (attempt in 0 until 4) {
                if (tryStartPlaybackWithDeviceDiscovery(token, uri, 0)) {
                    ok = true
                    break
                }
                delay(900L)
            }
            if (ok) {
                // v31.8.4: Verify Spotify actually switched off any stale previous-night track (e.g. Heeriye at 8 AM)
                delay(1_600L)
                switched = activeQueueItems.isEmpty() || isSpotifyPlayingRolledQueue(context)
                if (!switched) {
                    lastKnownPhoneDeviceId = null
                    if (tryStartPlaybackWithDeviceDiscovery(token, uri, 0)) {
                        delay(1_500L)
                        switched = activeQueueItems.isEmpty() || isSpotifyPlayingRolledQueue(context)
                    }
                }
                ok = switched
            }
        }
        DriveDiagnosticsLog.record(context, "WAKE_STEP", "step=AA_PENDING_RESUME ok=$ok switched=$switched", flushNow = true, channel = DiagChannel.BRAIN)
        DriveDiagnosticsLog.record(context, "AA_AUTOPLAY", "Completed pending BT roll handoff ok=$ok switched=$switched", flushNow = true, channel = DiagChannel.DRIVE)
        ok
    }

    fun getActiveQueueSnapshot(context: Context): Pair<String, List<QueueTrackItem>> {
        if (activeQueueItems.isNotEmpty()) return Pair(activeQueueLabel, activeQueueItems)
        val (label, saved) = SpotifyPrefsStore.getActiveQueue(context)
        val mapped = saved.map { QueueTrackItem(it.first, it.second, it.third) }
        activeQueueLabel = label
        activeQueueItems = mapped
        return Pair(label, mapped)
    }

    private fun publishActiveQueue(
        context: Context,
        label: String,
        items: List<QueueTrackItem>,
        backedByPlaylist: Boolean = true
    ) {
        activeQueueLabel = label
        activeQueueItems = items
        activeQueueBackedByPlaylist = backedByPlaylist
        lastQueuePublishedAtMs = System.currentTimeMillis()
        SpotifyPrefsStore.saveActiveQueue(context, label, items.map { Triple(it.uri, it.title, it.artist) })
        try {
            onActiveQueueChanged?.invoke(label, items)
        } catch (_: Throwable) {}
    }
    private const val PKG_YT_MUSIC = "com.google.android.apps.youtube.music"

    /** Shared application-lifetime IO scope for widgets, receivers, and trampoline activities (zero scope leaks). */
    private val appIoExceptionHandler = CoroutineExceptionHandler { _, _ -> }
    val appIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + appIoExceptionHandler)

    /** Bounded in-memory metadata cache (max 200 tracks) for word-by-word lyrics lookup. */
    private val metaCache = LruCache<String, CachedTrackMeta>(200)

    /** BeatWall v28.1 — Artist ID cache, real Spotify Artist Genres cache, & 12h Full Personal Taste Graph cache. */
    private data class PlaylistMiningResult(
        val tracks: List<SpotifyTrackCandidate>,
        val trackCoOccurrence: Map<String, Int>,
        val artistCoOccurrence: Map<String, Int>
    )

    private data class UserTasteProfile(
        val affinityArtistNames: Set<String>,
        val personalTracks: List<SpotifyTrackCandidate>
    )

    private data class TimedTracks(val tracks: List<SpotifyTrackCandidate>, val cachedAtMs: Long)
    private data class CombinedSearchResult(
        val bestMatchTrack: SpotifyTrackCandidate?,
        val tracks: List<SpotifyTrackCandidate>,
        val matchedArtist: Pair<String, String>?,
        val albumIds: List<String>,
        val playlists: List<Pair<String, Int>>
    )

    private val artistIdCache = LruCache<String, String>(160)
    private val artistGenresCache = LruCache<String, Set<String>>(500)
    private val discogCache = LruCache<String, TimedTracks>(80)
    private val playlistSliceCache = LruCache<String, TimedTracks>(80)
    private val albumLabelCache = LruCache<String, String>(400)
    private const val MEDIA_SLICE_TTL_MS = 30L * 60L * 1000L

    // BeatWall v31.1 — Real-RTT Soft Network Guard + Dec 2026 Personal-Tier Quota Shield
    private val consecutiveSlowOrFailedCalls = AtomicInteger(0)
    @Volatile private var chokedUntilMs: Long = 0L
    @Volatile private var appContextRef: Context? = null
    @Volatile private var quotaHydratedFromDisk: Boolean = false
    @Volatile private var quotaExceededUntilMs: Long = 0L
    @Volatile private var playlistFieldsSupported: Boolean = true
    @Volatile private var personalTierGenresStripped: Boolean = false
    private val consecutiveEmptyGenreBatches = AtomicInteger(0)

    fun isNetworkChoked(): Boolean = System.currentTimeMillis() < chokedUntilMs
    fun isQuotaExceededCooldown(context: Context? = null): Boolean {
        val ctx = context?.applicationContext ?: appContextRef
        if (ctx != null) {
            appContextRef = ctx
            if (!quotaHydratedFromDisk) {
                quotaHydratedFromDisk = true
                val persisted = SpotifyPrefsStore.getSpotifyQuotaCooldownUntilMs(ctx)
                if (persisted > quotaExceededUntilMs) {
                    quotaExceededUntilMs = persisted
                }
            }
        }
        return System.currentTimeMillis() < quotaExceededUntilMs
    }

    private fun recordQuotaCooldown(coolSec: Long, methodTag: String, rawRetryHdr: Long) {
        val until = System.currentTimeMillis() + coolSec * 1000L
        quotaExceededUntilMs = maxOf(quotaExceededUntilMs, until)
        quotaHydratedFromDisk = true
        val ctx = appContextRef
        if (ctx != null) {
            SpotifyPrefsStore.setSpotifyQuotaCooldownUntilMs(ctx, quotaExceededUntilMs)
        }
        val coolMin = (coolSec + 59L) / 60L
        DriveDiagnosticsLog.record(ctx, "QUOTA_429", "$methodTag retryAfter=${rawRetryHdr}s cooldown=${coolMin}m", flushNow = true, channel = DiagChannel.BRAIN)
    }

    private fun recordNetworkOutcome(elapsedMs: Long, failed: Boolean) {
        if (failed || elapsedMs > 1_800L) {
            if (consecutiveSlowOrFailedCalls.incrementAndGet() >= 2) {
                chokedUntilMs = System.currentTimeMillis() + 120_000L
            }
        } else if (elapsedMs < 900L) {
            consecutiveSlowOrFailedCalls.set(0)
            chokedUntilMs = 0L
        }
    }

    fun hasValidatedInternet(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: Throwable) {
            true
        }
    }

    private val AUTHENTIC_LABEL_KEYWORDS = listOf(
        "t-series", "sony music", "zee music", "yrf", "yash raj", "saregama", "tips",
        "amara muzik", "sarthak", "tarang", "aditya music", "lahari",
        "deutsche grammophon", "decca", "sony classical"
    )

    private fun labelBoostFor(albumName: String, boost: Float): Float {
        val key = albumName.trim().lowercase(Locale.US)
        if (key.isBlank()) return 0f
        val lbl = albumLabelCache.get(key) ?: return 0f
        return if (AUTHENTIC_LABEL_KEYWORDS.any { lbl.contains(it) }) boost else 0f
    }

    @Volatile private var cachedTasteProfile: UserTasteProfile? = null
    @Volatile private var cachedTasteAtMs: Long = 0L
    private val isFetchingTaste = AtomicBoolean(false)
    private const val TASTE_CACHE_MS = 12L * 60L * 60L * 1000L
    @Volatile private var cachedRecentIds: Set<String> = emptySet()
    @Volatile private var cachedRecentAtMs: Long = 0L
    private const val RECENTLY_PLAYED_CACHE_MS = 5L * 60L * 1000L
    @Volatile private var lastUpdatedPlaylistDesc: String = ""

    /** BeatWall v28.2 — Sub-Second Instant Launch Standby Pre-Warm Cache (20 min fresh). */
    private data class PreWarmedRoll(
        val presetId: String,
        val tracks: List<SpotifyTrackCandidate>,
        val dnaSummary: String,
        val sleepNote: String,
        val pureExplorer: Boolean,
        val isCarRoute: Boolean,
        val windowName: String,
        val createdAtMs: Long,
        val aiNote: String = ""
    )
    @Volatile private var lastLiveRollAtMs: Long = 0L

    /** BeatWall v31.9 — Disk-Backed Instant Standby Pre-Warm Cache (4h TTL, survives process death). */
    private val preWarmedRolls = ConcurrentHashMap<String, PreWarmedRoll>()
    private val isPreWarming = AtomicBoolean(false)
    private const val PREWARM_TTL_MS = 4L * 60L * 60L * 1000L
    private const val ENABLE_BG_PREWARM = true

    private fun savePreWarmedRollToDisk(context: Context, roll: PreWarmedRoll) {
        try {
            val arr = JSONArray()
            for (t in roll.tracks) {
                arr.put(JSONObject().apply {
                    put("id", t.id)
                    put("uri", t.uri)
                    put("name", t.name)
                    put("album", t.albumName)
                    put("artistId", t.primaryArtistId)
                    put("artist", t.primaryArtistName)
                    put("pop", t.popularity)
                    put("dur", t.durationMs)
                })
            }
            val root = JSONObject().apply {
                put("presetId", roll.presetId)
                put("dna", roll.dnaSummary)
                put("sleepNote", roll.sleepNote)
                put("pure", roll.pureExplorer)
                put("car", roll.isCarRoute)
                put("win", roll.windowName)
                put("at", roll.createdAtMs)
                put("aiNote", roll.aiNote)
                put("tracks", arr)
            }
            SpotifyPrefsStore.savePreWarmedRollJson(context, roll.presetId, root.toString())
        } catch (_: Throwable) {}
    }

    private fun loadPreWarmedRoll(context: Context, presetId: String): PreWarmedRoll? {
        preWarmedRolls[presetId]?.let { return it }
        val raw = SpotifyPrefsStore.getPreWarmedRollJson(context, presetId)
        if (raw.isBlank()) return null
        return try {
            val root = JSONObject(raw)
            val arr = root.optJSONArray("tracks") ?: return null
            val tracks = ArrayList<SpotifyTrackCandidate>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "")
                val uri = o.optString("uri", "")
                if (id.isBlank() || uri.isBlank()) continue
                tracks.add(
                    SpotifyTrackCandidate(
                        id = id,
                        uri = uri,
                        name = o.optString("name", ""),
                        albumName = o.optString("album", ""),
                        primaryArtistId = o.optString("artistId", ""),
                        primaryArtistName = o.optString("artist", ""),
                        popularity = o.optInt("pop", 0),
                        durationMs = o.optLong("dur", 0L)
                    )
                )
            }
            if (tracks.isEmpty()) return null
            PreWarmedRoll(
                presetId = root.optString("presetId", presetId),
                tracks = tracks,
                dnaSummary = root.optString("dna", ""),
                sleepNote = root.optString("sleepNote", ""),
                pureExplorer = root.optBoolean("pure", false),
                isCarRoute = root.optBoolean("car", false),
                windowName = root.optString("win", ""),
                createdAtMs = root.optLong("at", 0L),
                aiNote = root.optString("aiNote", "")
            ).also { preWarmedRolls[presetId] = it }
        } catch (_: Throwable) {
            null
        }
    }

    private fun hasFreshPreWarm(context: Context, preset: MoodPreset): Boolean {
        val warm = loadPreWarmedRoll(context, preset.id) ?: return false
        val curPure = SpotifyPrefsStore.isPureExplorer(context)
        val curCar = SpotifyPrefsStore.getRecentAudioRouteContext(context) == "CAR"
        val curWin = MoodDialMatrix.detectMicroSlot(context).name
        val routeOk = warm.isCarRoute == curCar || curWin != MicroSlot.DEEP_NIGHT_SLEEP.name
        return warm.presetId == preset.id &&
            warm.pureExplorer == curPure &&
            routeOk &&
            warm.windowName == curWin &&
            warm.tracks.isNotEmpty() &&
            System.currentTimeMillis() - warm.createdAtMs < PREWARM_TTL_MS
    }

    /** BeatWall v28.3 — Flushes 12h Taste Graph & Standby Pre-Warm caches immediately on Spotify reconnect. */
    fun invalidateTasteAndPreWarmCache() {
        cachedTasteProfile = null
        cachedTasteAtMs = 0L
        cachedRecentIds = emptySet()
        cachedRecentAtMs = 0L
        lastUpdatedPlaylistDesc = ""
        preWarmedRolls.clear()
        personalTierGenresStripped = false
        consecutiveEmptyGenreBatches.set(0)
        playlistFieldsSupported = true
    }

    /** BeatWall v31.9.3 — Clears in-memory and disk pre-warm caches when user flips High-Energy Bias in Settings. */
    fun invalidatePreWarmCache(context: Context) {
        preWarmedRolls.clear()
        SpotifyPrefsStore.clearPreWarmedRollJson(context, MoodPreset.AUTO_PILOT.id)
    }

    private fun isLowBatteryOrPowerSaver(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            if (pm?.isPowerSaveMode == true) return true
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
            val pct = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
            pct in 1..14
        } catch (_: Throwable) {
            false
        }
    }

    /** BeatWall v30.6.1 — Isolates AUTO_PILOT offline cache per MicroSlot so an 8 PM Bollywood cache NEVER leaks into an 8 AM Sacred drive. */
    private fun isCarRouteNow(context: Context): Boolean =
        SpotifyPrefsStore.getRecentAudioRouteContext(context) == "CAR"

    private fun offlineCacheKey(context: Context, preset: MoodPreset, overrideSlot: MicroSlot? = null): String {
        return if (preset == MoodPreset.AUTO_PILOT) {
            val routeTag = if (isCarRouteNow(context)) "car" else "home"
            val slot = overrideSlot ?: MoodDialMatrix.detectMicroSlot(context)
            "${preset.id}_${slot.name.lowercase(Locale.US)}_$routeTag"
        } else {
            preset.id
        }
    }

    private val SLOW_TITLE_REJECT_TOKENS = listOf(
        "lofi", "lo-fi", "slowed", "reverb", "sad version", "acoustic version",
        "unplugged", "lullaby", "deep sleep", "sleep music", "meditation",
        "adagio", "largo", "nocturne", "moonlight sonata"
    )

    /**
     * BeatWall v31.9.3 — Tiered Real Audio-Physics Energy Gate.
     * - Only filters tracks where phys != null (never falsely drops Odia/Sambalpuri/Devotional missing ReccoBeats).
     * - Classical uses BPM-only (>= 102 BPM) + slow-movement title guard so dynamic orchestral tracks survive.
     * - Honors High-Energy Bias + 15-min Skip-Energy Auto-Boost (+0.10f after 2 quick skips).
     */
    private fun enforceEnergyPhysicsGate(
        context: Context,
        candidates: List<SpotifyTrackCandidate>,
        physics: Map<String, TrackAudioPhysics>,
        preset: MoodPreset,
        isSleepActive: Boolean
    ): List<SpotifyTrackCandidate> {
        if (candidates.size < 6 || isSleepActive) return candidates
        if (preset == MoodPreset.SOOTHING || preset == MoodPreset.UNPLUGGED) return candidates
        val highEnergy = SpotifyPrefsStore.isHighEnergyBiasEnabled(context) ||
            preset == MoodPreset.ENERGETIC || preset == MoodPreset.DJ_EDM || preset == MoodPreset.MASHUPS
        if (!highEnergy) return candidates

        val boost = SpotifyPrefsStore.getSessionEnergyBoost(context)
        fun hasSlowTag(t: SpotifyTrackCandidate): Boolean {
            val hay = "${t.name} ${t.albumName}".lowercase(Locale.US)
            return SLOW_TITLE_REJECT_TOKENS.any { hay.contains(it) }
        }

        val tagClean = candidates.filter { !hasSlowTag(it) }.ifEmpty { candidates }
        val result: List<SpotifyTrackCandidate> = if (preset == MoodPreset.CLASSICAL) {
            val fast = tagClean.filter { t ->
                val p = physics[t.id]
                p == null || p.tempo >= 102f
            }
            if (fast.size >= 10) fast else {
                val mod = tagClean.filter { t ->
                    val p = physics[t.id]
                    p == null || p.tempo >= 90f
                }
                if (mod.size >= 8) mod else tagClean
            }
        } else {
            val hardClean = tagClean.filter { t ->
                val p = physics[t.id]
                p == null || (p.energy >= 0.38f && !(p.energy < 0.45f && p.tempo < 86f))
            }.ifEmpty { tagClean }

            val strictFloor = (0.56f + boost).coerceAtMost(0.74f)
            val strict = hardClean.filter { t ->
                val p = physics[t.id]
                p == null || (p.energy >= strictFloor && p.tempo >= 96f)
            }
            if (strict.size >= 10) {
                strict
            } else {
                val relaxedFloor = (0.46f + boost * 0.5f).coerceAtMost(0.62f)
                val relaxed = hardClean.filter { t ->
                    val p = physics[t.id]
                    p == null || p.energy >= relaxedFloor
                }
                if (relaxed.size >= 8) relaxed else hardClean
            }
        }

        val dropped = (candidates.size - result.size).coerceAtLeast(0)
        if (dropped > 0 || boost > 0f) {
            DriveDiagnosticsLog.record(
                context,
                "ENERGY_GATE",
                "preset=${preset.shortLabel} in=${candidates.size} out=${result.size} drop=$dropped phys=${physics.size} boost=${String.format(Locale.US, "%.2f", boost)}",
                channel = DiagChannel.BRAIN
            )
        }
        return result
    }

    /**
     * BeatWall v31.9.3 — Multi-Language Variety Interleaver (Round-Robin: Hindi -> English -> Odia/Sambalpuri -> South).
     * Applied on multi-language daytime/evening BeatFlow slots so no single language dominates consecutive tracks.
     */
    private fun interleaveLanguageBuckets(tracks: List<SpotifyTrackCandidate>): List<SpotifyTrackCandidate> {
        if (tracks.size < 4) return tracks
        val odiaTokens = listOf(
            "humane sagar", "ira mohanty", "tapu mishra", "bibhu kishore", "swayam padhi",
            "kuldeep pattanaik", "diptirekha", "ananya sritam", "aseema panda", "satyajeet pradhan",
            "akshaya mohanty", "prafulla kar", "mantu chhuria", "umakanta barik", "jitendra haripal",
            "babushaan", "kumar bapi", "goodly rath", "prem anand", "abhijit majumdar",
            "odia", "sambalpuri", "rangabati", "nabama sreni", "dalkhai", "rasarkeli"
        )
        val southTokens = listOf(
            "anirudh", "devi sri prasad", "thaman", "yuvan", "harris jayaraj", "sid sriram",
            "vijay prakash", "shankar mahadevan", "dhanush", "g. v. prakash", "santhosh narayanan",
            "telugu", "tamil", "kannada", "malayalam", "kgf", "pushpa", "devara", "leo", "salaar", "kalki", "rrr", "vikram", "jailer"
        )
        val hindiTokens = listOf(
            "arijit", "shreya", "pritam", "vishal", "shekhar", "amit trivedi", "shankar", "ehsaan",
            "rahman", "atif", "sonu nigam", "kk", "mohit chauhan", "badshah", "diljit", "jubin",
            "sachet", "mithoon", "sachin-jigar", "sunidhi", "neha kakkar", "darshan raval",
            "karan aujla", "ap dhillon", "honey singh", "mika singh", "raftaar", "divine",
            "tanishk", "b praak", "javed ali", "neeti mohan", "tulsi kumar", "armaan malik",
            "monali", "palak", "asees", "stebin", "shilpa rao", "papon", "benny dayal",
            "nakash", "sukhwinder", "daler", "himesh", "shaan", "udit narayan", "alka yagnik",
            "bollywood", "hindi", "punjabi", "from \"", "original motion picture"
        )

        // Preserve DJ-chosen Track #1 opener; interleave Tracks #2..N across language buckets!
        val opener = tracks.first()
        val tail = tracks.drop(1)

        val buckets = linkedMapOf(
            "HINDI" to ArrayDeque<SpotifyTrackCandidate>(),
            "ENGLISH" to ArrayDeque<SpotifyTrackCandidate>(),
            "ODIA" to ArrayDeque<SpotifyTrackCandidate>(),
            "SOUTH" to ArrayDeque<SpotifyTrackCandidate>()
        )

        for (t in tail) {
            val hay = "${t.name} ${t.primaryArtistName} ${t.albumName}".lowercase(Locale.US)
            val key = when {
                odiaTokens.any { hay.contains(it) } -> "ODIA"
                southTokens.any { hay.contains(it) } -> "SOUTH"
                hindiTokens.any { hay.contains(it) } -> "HINDI"
                else -> "ENGLISH"
            }
            buckets[key]?.addLast(t)
        }

        val nonEmpty = buckets.values.count { it.isNotEmpty() }
        if (nonEmpty <= 1) return tracks

        val out = ArrayList<SpotifyTrackCandidate>(tracks.size)
        out.add(opener)
        val order = listOf("HINDI", "ENGLISH", "ODIA", "SOUTH")
        while (out.size < tracks.size) {
            var added = false
            for (k in order) {
                val dq = buckets[k] ?: continue
                if (dq.isNotEmpty()) {
                    out.add(dq.removeFirst())
                    added = true
                }
            }
            if (!added) break
        }
        return out
    }

    /**
     * BeatWall v30.5 — Fresh Opener Ring-Buffer + 5-Minute Car Commute Opener Rule.
     * Ensures Track #1 is never repeated from the last 12 openers, and in CAR mode prefers
     * an instant-hook 2:15–5:45 track as Track #1 so a 5-minute drive hits immediately,
     * while Tracks #2–#24 preserve the full ~1.5-hour Long Outing arc.
     */
    private fun applyFreshOpenerRule(
        context: Context,
        tracks: List<SpotifyTrackCandidate>,
        isCarRoute: Boolean
    ): List<SpotifyTrackCandidate> {
        if (tracks.size < 2) return tracks
        val recentOpeners = SpotifyPrefsStore.getRecentOpenerIds(context).toSet()
        val list = tracks.toMutableList()
        val searchLimit = minOf(list.size, 10)
        fun isIdealCarOpener(t: SpotifyTrackCandidate): Boolean =
            t.durationMs in 135_000L..345_000L

        var bestIdx = -1
        if (isCarRoute) {
            for (i in 0 until searchLimit) {
                if (!SpotifyPrefsStore.isServedTrack(recentOpeners, list[i].id, list[i].name) && isIdealCarOpener(list[i])) {
                    bestIdx = i
                    break
                }
            }
        }
        if (bestIdx < 0) {
            for (i in 0 until searchLimit) {
                if (!SpotifyPrefsStore.isServedTrack(recentOpeners, list[i].id, list[i].name)) {
                    bestIdx = i
                    break
                }
            }
        }
        if (bestIdx < 0 && isCarRoute) {
            for (i in 0 until searchLimit) {
                if (isIdealCarOpener(list[i])) {
                    bestIdx = i
                    break
                }
            }
        }
        if (bestIdx > 0) {
            val opener = list.removeAt(bestIdx)
            list.add(0, opener)
        }
        return list
    }

    /** BeatWall v31.0 — Ensures no two adjacent tracks share the same primary artist OR the same movie/album. */
    private fun separateAdjacentArtists(tracks: List<SpotifyTrackCandidate>): List<SpotifyTrackCandidate> {
        if (tracks.size < 3) return tracks
        fun clashes(a: SpotifyTrackCandidate, b: SpotifyTrackCandidate): Boolean {
            if (a.primaryArtistId.isNotBlank() && a.primaryArtistId == b.primaryArtistId) return true
            val albA = a.albumName.trim().lowercase(Locale.US)
            val albB = b.albumName.trim().lowercase(Locale.US)
            return albA.length >= 4 && albA == albB
        }
        val res = tracks.toMutableList()
        for (i in 1 until res.size) {
            if (clashes(res[i], res[i - 1])) {
                var swapIdx = -1
                for (j in i + 1 until res.size) {
                    val prevOk = !clashes(res[j], res[i - 1])
                    val nextOk = (i + 1 >= res.size) || !clashes(res[j], res[i + 1])
                    if (prevOk && nextOk) {
                        swapIdx = j
                        break
                    }
                }
                if (swapIdx > 0) {
                    val tmp = res[i]
                    res[i] = res[swapIdx]
                    res[swapIdx] = tmp
                }
            }
        }
        return res
    }

    /** BeatWall v31.0 — Real-Play History: records ONLY tracks the user actually listened to (never burns unplayed queue items). */
    fun recordActuallyPlayedTrack(context: Context, title: String, artist: String, isSilentLike: Boolean) {
        if (title.isBlank()) return
        val lowT = title.trim().lowercase(Locale.US)
        val (_, qSnap) = getActiveQueueSnapshot(context)
        val matchedUri = qSnap.firstOrNull { it.title.trim().lowercase(Locale.US) == lowT }?.uri
            ?: qSnap.firstOrNull {
                val qt = it.title.trim().lowercase(Locale.US)
                qt.isNotBlank() && (qt.contains(lowT) || lowT.contains(qt))
            }?.uri
        val trackId = matchedUri?.substringAfterLast(":")?.trim().orEmpty()
        if (trackId.isBlank() && SpotifyPrefsStore.normalizeTitleKey(title).isEmpty()) return
        if (isSilentLike) {
            SpotifyPrefsStore.recordSilentLikedTrackId(context, trackId, title)
        } else {
            SpotifyPrefsStore.recordPlayedTrackId(context, trackId, title)
        }
    }

    fun lookupCachedTrackMeta(title: String): CachedTrackMeta? {
        if (title.isBlank()) return null
        return metaCache.get(title.trim().lowercase(Locale.US))
    }

    fun lookupCachedGenres(title: String): Set<String> {
        val meta = lookupCachedTrackMeta(title) ?: return emptySet()
        if (meta.genres.isNotEmpty()) return meta.genres
        if (meta.primaryArtistId.isNotBlank()) {
            return artistGenresCache.get(meta.primaryArtistId) ?: emptySet()
        }
        return emptySet()
    }

    suspend fun triggerMood(context: Context, preset: MoodPreset): MoodLaunchResult = withContext(Dispatchers.IO) {
        appCtxRef = context.applicationContext
        activeRolls.incrementAndGet()
        lastRollStartedAtMs = System.currentTimeMillis()
        try {
            val pref = SpotifyPrefsStore.getPlayerPref(context)
            val useYouTubeMusic = when (pref) {
                MoodPlayerPref.YT_MUSIC -> true
                MoodPlayerPref.SPOTIFY -> false
                MoodPlayerPref.AUTO -> {
                    val lastPkg = SpotifyPrefsStore.getLastPlayerPackage(context)
                    if (!SpotifyPrefsStore.isConnected(context)) {
                        true
                    } else {
                        lastPkg == PKG_YT_MUSIC
                    }
                }
            }

            val t0 = System.currentTimeMillis()
            val result = if (useYouTubeMusic) {
                triggerYouTubeMusicMood(context, preset)
            } else {
                withTimeoutOrNull(22_000L) {
                    triggerSpotifyMood(context, preset)
                } ?: run {
                    armNetworkRecoveryRetry(context, preset)
                    DriveDiagnosticsLog.record(
                        context,
                        "WAKE_STEP",
                        "step=ROLL_TIMEOUT_22S preset=${preset.shortLabel}",
                        flushNow = true,
                        channel = DiagChannel.BRAIN
                    )
                    MoodLaunchResult(
                        false,
                        "Signal stalled — will auto-play when 5G settles",
                        "",
                        0
                    )
                }
            }
            val rollSummary = "preset=${preset.shortLabel} ok=${result.success} tracks=${result.trackCount} dt=${System.currentTimeMillis() - t0}ms dna='${result.dnaSummary.take(100)}' msg='${result.message.take(140)}'"
            DriveDiagnosticsLog.record(context, "ROLL", rollSummary, flushNow = true, channel = DiagChannel.BRAIN)
            if (BeatWallAutoMediaService.isAndroidAutoConnectedNow) {
                DriveDiagnosticsLog.record(context, "ROLL", rollSummary, flushNow = true, channel = DiagChannel.DRIVE)
            }
            return@withContext result
        } finally {
            activeRolls.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
    }

    /**
     * BeatWall v23.3 — 1-Tap Love (♡): Saves to BeatWall Loved Vault + boosts artist in MoodDial,
     * and when Spotify is active, saves the track directly to Spotify Liked Songs (PUT /v1/me/tracks).
     */
    suspend fun loveCurrentTrack(context: Context): MoodLaunchResult = withContext(Dispatchers.IO) {
        val cur = MediaSessionTracker.getInstance(context).getCurrentState()
        val title = cur?.title?.trim().orEmpty().ifBlank {
            SpotifyPrefsStore.getNowPlayingWidgetTitle(context).orEmpty()
        }
        val artist = cur?.artist?.trim().orEmpty().ifBlank {
            SpotifyPrefsStore.getNowPlayingWidgetArtist(context)
        }
        if (title.isBlank()) {
            return@withContext MoodLaunchResult(false, "Play a song first to save it ♡")
        }
        val shortTitle = if (title.length > 26) title.take(25).trimEnd() + "…" else title
        SpotifyPrefsStore.recordLovedTrack(context, title, artist, boostWeight = 2)

        val pkg = cur?.packageName.orEmpty().ifBlank { SpotifyPrefsStore.getLastPlayerPackage(context) }
        val useSpotify = pkg == PKG_SPOTIFY || (pkg != PKG_YT_MUSIC && SpotifyPrefsStore.isConnected(context))

        if (useSpotify && SpotifyPrefsStore.isConnected(context)) {
            val token = SpotifyAuthManager.getValidAccessToken(context)
            if (token != null) {
                val trackId = fetchCurrentlyPlayingTrackId(token)
                    ?: searchTracks(token, "$title $artist".trim(), 0).firstOrNull()?.id
                if (!trackId.isNullOrBlank()) {
                    val uriEnc = try { URLEncoder.encode("spotify:track:$trackId", "UTF-8") } catch (_: Exception) { "spotify:track:$trackId" }
                    var (code, _) = apiSend(token, "PUT", "https://api.spotify.com/v1/me/library?uris=$uriEnc", "")
                    if (code !in 200..299 && code != 403) {
                        val payload = JSONObject().put("ids", JSONArray().put(trackId)).toString()
                        code = apiSend(token, "PUT", "https://api.spotify.com/v1/me/tracks", payload).first
                    }
                    if (code in 200..299) {
                        SpotifyPrefsStore.invalidateLikedTracksCache(context)
                        return@withContext MoodLaunchResult(true, "♥ Saved \"$shortTitle\" to Spotify Liked Songs")
                    }
                    if (code == 403) {
                        return@withContext MoodLaunchResult(
                            true,
                            "♥ Loved in BeatWall · Reconnect Spotify once to sync Liked Songs"
                        )
                    }
                }
            }
        }
        return@withContext MoodLaunchResult(true, "♥ Loved \"$shortTitle\" · Artist boosted in MoodDial")
    }

    /**
     * BeatWall v23.3 — "More Like This Song" Instant Radio:
     * Seeds a fresh 24-track Spotify playlist or 50-track YT Music RDAMVM radio directly from the current song.
     */
    /** BeatWall v28.5 — 1-Tap Snapshot of current live BeatWall mix into a permanent shareable Spotify playlist. */
    suspend fun saveCurrentPlaylistSnapshot(context: Context): MoodLaunchResult = withContext(Dispatchers.IO) {
        if (!SpotifyPrefsStore.isConnected(context)) {
            return@withContext MoodLaunchResult(false, "Connect Spotify inside BeatWall first")
        }
        val token = SpotifyAuthManager.getValidAccessToken(context)
            ?: return@withContext MoodLaunchResult(false, "Spotify session expired — reconnect in BeatWall")

        val (rawLabel, items) = getActiveQueueSnapshot(context)
        val uris = items.map { it.uri }.filter { it.startsWith("spotify:track:") }.distinct()
        if (uris.isEmpty()) {
            return@withContext MoodLaunchResult(false, "Play a BeatWall mix first to save it")
        }
        val cleanLabel = rawLabel
            .replace("Up Next · ", "", ignoreCase = true)
            .replace("Cached · ", "", ignoreCase = true)
            .trim()
            .ifBlank { "MoodDial Mix" }
        val dateStr = try { SimpleDateFormat("dd MMM", Locale.US).format(Date()) } catch (_: Throwable) { "Saved" }
        val playlistTitle = "BeatWall · $cleanLabel · $dateStr"

        val createPayload = JSONObject()
            .put("name", playlistTitle)
            .put("public", false)
            .put("description", "Saved from BeatWall MoodDial ($cleanLabel · ${uris.size} tracks)")
            .toString()
        val (createCode, createResp) = apiSend(token, "POST", "https://api.spotify.com/v1/me/playlists", createPayload)
        if (createCode !in 200..299 || createResp.isNullOrBlank()) {
            return@withContext MoodLaunchResult(false, "Could not create playlist (HTTP $createCode)")
        }
        val newId = try { JSONObject(createResp).optString("id", "") } catch (_: Throwable) { "" }
        if (newId.isBlank()) {
            return@withContext MoodLaunchResult(false, "Could not read created playlist ID")
        }
        val (putOk, putErr) = replacePlaylistItems(token, newId, uris)
        if (!putOk) {
            return@withContext MoodLaunchResult(false, "Created playlist but couldn't add tracks ($putErr)")
        }
        val shareUrl = "https://open.spotify.com/playlist/$newId"
        Handler(Looper.getMainLooper()).post {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Spotify Playlist", shareUrl))
            } catch (_: Throwable) {}
        }
        return@withContext MoodLaunchResult(
            true,
            "Saved \"$playlistTitle\" (${uris.size} tracks) · Link copied",
            cleanLabel,
            uris.size
        )
    }

    /** BeatWall v28.5 — 4-Catalog Precision Quick Search (Tracks best_match + Albums + Artist Discography + Relevance-Scored Playlists + Genre Shield). */
    suspend fun triggerCustomSearch(
        context: Context,
        rawQuery: String,
        modeFilter: SearchModeFilter = SearchModeFilter.AUTO
    ): MoodLaunchResult = withContext(Dispatchers.IO) {
        val cleanQ = rawQuery.trim()
        if (cleanQ.isBlank()) return@withContext MoodLaunchResult(false, "Enter a keyword to search")

        val nowTitle = SpotifyPrefsStore.getNowPlayingWidgetTitle(context)
        val nowArtist = SpotifyPrefsStore.getNowPlayingWidgetArtist(context)
        val pref = SpotifyPrefsStore.getPlayerPref(context)
        val useYtMusic = when (pref) {
            MoodPlayerPref.YT_MUSIC -> true
            MoodPlayerPref.SPOTIFY -> false
            MoodPlayerPref.AUTO -> !SpotifyPrefsStore.isConnected(context) ||
                SpotifyPrefsStore.getLastPlayerPackage(context) == PKG_YT_MUSIC
        }

        // Overlap Tier-1/Tier-2 AI DJ Planning with Spotify token fetch for zero wasted latency!
        var blueprint: DjSearchBlueprint
        var token: String? = null
        if (useYtMusic) {
            blueprint = AiDjBrain.planSearch(context, cleanQ, modeFilter, nowTitle, nowArtist)
            val picked = blueprint.ytMusicQuery.ifBlank { cleanQ }
            if (blueprint.wallpaperMood != null) {
                SpotifyPrefsStore.setActiveMoodId(context, blueprint.wallpaperMood.id)
            }
            SpotifyPrefsStore.setLastDnaLabel(context, blueprint.djBadge)
            val playIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage(PKG_YT_MUSIC)
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Media.ENTRY_CONTENT_TYPE)
                putExtra(SearchManager.QUERY, picked)
                putExtra(Intent.EXTRA_TEXT, picked)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launched = if (!canLaunchForegroundActivity(context)) false else try {
                context.startActivity(playIntent)
                true
            } catch (_: Throwable) {
                try {
                    val enc = URLEncoder.encode(picked, "UTF-8")
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/search?q=$enc")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    true
                } catch (_: Throwable) { false }
            }
            return@withContext if (launched) {
                MoodLaunchResult(true, "YT Music (${blueprint.sourceTier}): ${blueprint.djBadge}", blueprint.djBadge, 1)
            } else {
                MoodLaunchResult(false, "YouTube Music app not found")
            }
        }

        if (!SpotifyPrefsStore.isConnected(context)) {
            return@withContext MoodLaunchResult(false, "Connect Spotify inside BeatWall first")
        }

        appContextRef = context.applicationContext
        // BeatWall v31.5.10 — Instant dead-zone / Spotify-429 cached fallback (< 5 ms, zero wasted AI/API calls)
        val csNoNet = !hasValidatedInternet(context)
        val csQuotaCooldown = !csNoNet && isQuotaExceededCooldown(context)
        if (csNoNet || csQuotaCooldown) {
            val cachedCustom = SpotifyPrefsStore.getCachedMoodQueue(context, "custom_last")
            val savedPlId = SpotifyPrefsStore.getPlaylistId(context)
            val fallbackUri = cachedCustom.firstOrNull()?.first?.takeIf { it.isNotBlank() }
                ?: savedPlId.takeIf { it.isNotBlank() }?.let { "spotify:playlist:$it" }
            if (!fallbackUri.isNullOrBlank()) {
                val label = if (csQuotaCooldown) "Cached · Last Search" else "Offline · Last Search"
                if (cachedCustom.isNotEmpty()) {
                    publishActiveQueue(context, label, cachedCustom.map { QueueTrackItem(it.first, it.second, it.third) })
                }
                val woke = wakeSpotifyViaMediaBrowser(context, fallbackUri, null) ||
                    sendTargetedMediaPlayButton(context, PKG_SPOTIFY)
                if (woke) {
                    val reason = if (csQuotaCooldown) "quota429" else "noNet"
                    val msg = if (csQuotaCooldown) "Cached Mix (Spotify cooldown) · Last Search" else "Offline Cache · Resumed last search"
                    DriveDiagnosticsLog.record(context, "OFFLINE_FALLBACK", "preset=CustomSearch tracks=${cachedCustom.size} reason=$reason", flushNow = true, channel = DiagChannel.BRAIN)
                    return@withContext MoodLaunchResult(true, msg, if (csQuotaCooldown) "Cached" else "Offline", cachedCustom.size)
                }
            }
            return@withContext if (csQuotaCooldown) {
                MoodLaunchResult(false, "Spotify rate-limit cooldown active — open Spotify directly or retry later")
            } else {
                MoodLaunchResult(false, "No internet connection — tap again when signal returns")
            }
        }

        val myGen = launchGeneration.incrementAndGet()
        activeRolls.incrementAndGet()
        lastRollStartedAtMs = System.currentTimeMillis()
        try {
        coroutineScope {
            val bpDef = async(Dispatchers.IO) { AiDjBrain.planSearch(context, cleanQ, modeFilter, nowTitle, nowArtist) }
            val tokDef = async(Dispatchers.IO) { SpotifyAuthManager.getValidAccessToken(context) }
            blueprint = bpDef.await()
            token = tokDef.await()
        }
        val validToken = token ?: run {
            if (SpotifyAuthManager.lastTokenFailureWasNetwork) {
                val cachedCustom = SpotifyPrefsStore.getCachedMoodQueue(context, "custom_last")
                val savedPlId = SpotifyPrefsStore.getPlaylistId(context)
                val fallbackUri = cachedCustom.firstOrNull()?.first?.takeIf { it.isNotBlank() }
                    ?: savedPlId.takeIf { it.isNotBlank() }?.let { "spotify:playlist:$it" }
                if (!fallbackUri.isNullOrBlank()) {
                    val woke = wakeSpotifyViaMediaBrowser(context, fallbackUri, null) ||
                        sendTargetedMediaPlayButton(context, PKG_SPOTIFY)
                    if (woke) {
                        DriveDiagnosticsLog.record(context, "OFFLINE_FALLBACK", "preset=CustomSearch tracks=${cachedCustom.size} reason=weakSignal", flushNow = true, channel = DiagChannel.BRAIN)
                        return@withContext MoodLaunchResult(true, "Offline Cache · Weak mobile signal", "Offline", cachedCustom.size)
                    }
                }
                return@withContext MoodLaunchResult(false, "Weak mobile signal — tap again to search")
            }
            return@withContext MoodLaunchResult(false, "Spotify session expired — reconnect in BeatWall")
        }

        val plan = MoodDialMatrix.buildCustomSearchPlan(blueprint.cleanQuery)
        val localVaultIds = SpotifyPrefsStore.getServedTrackIds(context)
        val mutedArtists = SpotifyPrefsStore.getMutedArtists(context)

        // Tier-1 Instant Local Loved/Vault recall (< 2 ms)
        val localVaultMatches = LocalSearchBrain.findLocalVaultMatches(context, blueprint, maxHits = 5)

        var recentIds: Set<String> = emptySet()
        var bestMatchTrack: SpotifyTrackCandidate? = null
        var directBestTracks: List<SpotifyTrackCandidate> = emptyList()
        var operatorTracks: List<SpotifyTrackCandidate> = emptyList()
        var expandedTracks: List<SpotifyTrackCandidate> = emptyList()
        var albumTracks: List<SpotifyTrackCandidate> = emptyList()
        var matchedArtistId: String? = null
        var artistDiscogTracks: List<SpotifyTrackCandidate> = emptyList()
        var playlistMining = PlaylistMiningResult(emptyList(), emptyMap(), emptyMap())
        var reccoSeedTracks: List<SpotifyTrackCandidate> = emptyList()

        val allBroadQueries = (blueprint.spotifyBroadQueries + plan.trackQueries).distinct().take(4)

        val opBag = java.util.Collections.synchronizedList(ArrayList<SpotifyTrackCandidate>())
        val expandedBag = java.util.Collections.synchronizedList(ArrayList<SpotifyTrackCandidate>())
        val sem = Semaphore(6)
        val searchTimeoutMs = if (isNetworkChoked()) 4_500L else 3_800L
        withTimeoutOrNull(searchTimeoutMs) {
            coroutineScope {
                launch(Dispatchers.IO) { sem.withPermit { recentIds = fetchRecentlyPlayedIds(validToken) } }
                // BeatWall v31.1 — 4-in-1 Dec 2026 Combined best_match Search (1 call instead of 4!)
                val combinedDef = async(Dispatchers.IO) {
                    sem.withPermit { searchCombinedBestMatch(validToken, blueprint.cleanQuery, plan.coreTokens) }
                }
                for (opQ in blueprint.spotifyOperatorQueries.distinct().take(2)) {
                    launch(Dispatchers.IO) { sem.withPermit { opBag.addAll(searchTracks(validToken, opQ, 0)) } }
                }
                for ((idx, q) in allBroadQueries.withIndex()) {
                    launch(Dispatchers.IO) {
                        sem.withPermit {
                            val r = searchTracksBestMatch(validToken, q, if (idx == 0) 0 else Random.nextInt(3))
                            expandedBag.addAll(if (r.size < 3) r + searchTracks(validToken, q, 0) else r)
                        }
                    }
                }
                if (blueprint.seedFromNowPlaying && !nowTitle.isNullOrBlank()) {
                    launch(Dispatchers.IO) {
                        val nowHits = sem.withPermit { searchTracksBestMatch(validToken, "$nowTitle ${nowArtist.orEmpty()}".trim(), 0) }
                        val seedId = nowHits.firstOrNull()?.id
                        if (!seedId.isNullOrBlank() && !isNetworkChoked()) {
                            reccoSeedTracks = ReccoBeatsClient.fetchRecommendationCandidates(
                                seeds = listOf(seedId),
                                targetEnergy = blueprint.targetEnergy,
                                targetTempo = blueprint.targetBpm,
                                size = 16
                            )
                        }
                    }
                }

                val combined = combinedDef.await()
                bestMatchTrack = combined.bestMatchTrack
                directBestTracks = combined.tracks
                val albLimit = if (blueprint.intent == "ALBUM") 5 else 3
                launch(Dispatchers.IO) {
                    sem.withPermit {
                        val ids = combined.albumIds.take(albLimit)
                        albumTracks = if (ids.isNotEmpty()) {
                            fetchAlbumsByIds(validToken, ids, maxTracksPerAlbum = 8)
                        } else {
                            val albQ = if (modeFilter == SearchModeFilter.ALBUM || blueprint.intent == "ALBUM") blueprint.cleanQuery else plan.albumQuery
                            searchAlbumsAndFetchTracks(validToken, albQ, limit = albLimit)
                        }
                    }
                }
                launch(Dispatchers.IO) {
                    val matched = combined.matchedArtist
                    if (matched != null) {
                        matchedArtistId = matched.first
                        artistDiscogTracks = sem.withPermit { fetchArtistDiscographyTracksByName(validToken, matched.second) }
                    }
                }
                launch(Dispatchers.IO) {
                    if (combined.playlists.isNotEmpty()) {
                        val pickedPls = combined.playlists.distinctBy { it.first }.take(3)
                        val slices = coroutineScope {
                            pickedPls.map { (plId, total) ->
                                async(Dispatchers.IO) {
                                    sem.withPermit {
                                        val maxOff = (total - 40).coerceIn(0, 60)
                                        val offset = if (maxOff > 0) Random.nextInt(minOf(maxOff, 20) + 1) else 0
                                        fetchPlaylistTracksSlice(validToken, plId, offset)
                                    }
                                }
                            }.awaitAll()
                        }
                        val tCo = HashMap<String, Int>()
                        val aCo = HashMap<String, Int>()
                        val merged = ArrayList<SpotifyTrackCandidate>()
                        for (slice in slices) {
                            val sT = HashSet<String>()
                            val sA = HashSet<String>()
                            for (t in slice) {
                                merged.add(t)
                                if (sT.add(t.id)) tCo[t.id] = (tCo[t.id] ?: 0) + 1
                                if (sA.add(t.primaryArtistId)) aCo[t.primaryArtistId] = (aCo[t.primaryArtistId] ?: 0) + 1
                            }
                        }
                        playlistMining = PlaylistMiningResult(merged.distinctBy { it.id }, tCo, aCo)
                    } else {
                        val plQueries = (blueprint.spotifyBroadQueries.take(2) + plan.playlistQueries).distinct().take(2)
                        playlistMining = mineRelevantPlaylistsForQuery(validToken, plQueries, plan.coreTokens, maxPlaylists = 3, sem = sem)
                    }
                }
            }
        }
        operatorTracks = synchronized(opBag) { opBag.toList() }
        expandedTracks = synchronized(expandedBag) { expandedBag.toList() }

        val bestMatchPrefix = listOfNotNull(bestMatchTrack)
        val directBestIds = (bestMatchPrefix.map { it.id } + directBestTracks.map { it.id } + operatorTracks.map { it.id }).toSet()
        val albumTrackIds = albumTracks.map { it.id }.toSet()
        val artistDiscogIds = artistDiscogTracks.map { it.id }.toSet()
        val localVaultMatchIds = localVaultMatches.map { it.id }.toSet()
        val rawCandidates = (
            bestMatchPrefix + operatorTracks + directBestTracks + reccoSeedTracks + artistDiscogTracks +
            playlistMining.tracks + albumTracks + expandedTracks + localVaultMatches
        ).distinctBy { it.id }

        // Run Spotify Artist Genres + Free ReccoBeats Audio-Physics in parallel (skip ReccoBeats if network is choked)
        var audioPhysics: Map<String, TrackAudioPhysics> = emptyMap()
        coroutineScope {
            val gDef = async(Dispatchers.IO) {
                val candidateArtistIds = rawCandidates.map { it.primaryArtistId }.filter { it.isNotBlank() }.distinct().take(100)
                fetchArtistGenresBatch(validToken, candidateArtistIds)
            }
            val pDef = async(Dispatchers.IO) {
                if (isNetworkChoked()) emptyMap()
                else ReccoBeatsClient.fetchAudioFeaturesBatch(rawCandidates.map { it.id }.take(40), timeoutMs = 850)
            }
            gDef.await()
            audioPhysics = pDef.await()
        }

        val excludeTermsLow = blueprint.excludeTerms.map { it.lowercase(Locale.US) }.filter { it.isNotBlank() }

        // Deterministic pre-computed relevance + audio-physics + co-occurrence + restored album.label ranking
        val scoredCandidates = rawCandidates.map { t ->
            val hay = "${t.name} ${t.primaryArtistName} ${t.albumName}".lowercase(Locale.US)
            var coreHits = 0
            for (tok in plan.coreTokens) {
                if (hay.contains(tok)) coreHits++
            }
            var moodHits = 0
            for (tok in plan.moodTokens) {
                if (hay.contains(tok)) moodHits++
            }
            val tCo = playlistMining.trackCoOccurrence[t.id] ?: 0
            val aCo = playlistMining.artistCoOccurrence[t.primaryArtistId] ?: 0
            val isTargetArtist = matchedArtistId != null && t.primaryArtistId == matchedArtistId

            var score = Random.nextFloat() * 0.40f
            if (bestMatchTrack?.id == t.id) score += 5.0f
            if (isTargetArtist) score += 4.2f
            if (t.id in directBestIds) score += 2.3f
            if (t.id in localVaultMatchIds) score += 1.5f
            if (coreHits > 0) score += 2.6f + (minOf(coreHits, 3) * 0.6f)
            if (moodHits > 0) score += 0.9f + (minOf(moodHits, 2) * 0.35f)
            if (tCo >= 2) score += 1.6f + (tCo * 0.3f)
            else if (tCo == 1) score += 0.7f
            if (aCo >= 2) score += 0.45f
            if (t.id in albumTrackIds) score += if (blueprint.intent == "ALBUM") 3.0f else 0.55f
            if (t.id in artistDiscogIds) score += 1.2f
            score += labelBoostFor(t.albumName, 2.5f)

            // ReccoBeats physics alignment bonus / penalty
            val phys = audioPhysics[t.id]
            if (phys != null) {
                blueprint.targetEnergy?.let { te ->
                    val diff = kotlin.math.abs(phys.energy - te)
                    score += (1.0f - (diff * 2.0f)).coerceIn(-1.4f, 1.2f)
                }
                blueprint.minEnergy?.let { minE ->
                    if (phys.energy < minE) score -= 2.6f
                }
                blueprint.maxEnergy?.let { maxE ->
                    if (phys.energy > maxE) score -= 2.6f
                }
                blueprint.targetBpm?.let { tb ->
                    val bpmDiff = kotlin.math.abs(phys.tempo - tb)
                    if (bpmDiff <= 18f) score += 0.7f
                }
            }

            if (plan.coreTokens.isNotEmpty() && coreHits == 0 && tCo == 0 && !isTargetArtist && t.id !in directBestIds && !blueprint.seedFromNowPlaying) {
                score -= 2.2f
            }
            t to score
        }.sortedByDescending { it.second }.map { it.first }

        val targetSize = TARGET_TRACKS_NORMAL
        val chosen = ArrayList<SpotifyTrackCandidate>(targetSize)
        val usedIds = HashSet<String>()
        val usedTitleRoots = HashSet<String>()
        val artistCounts = HashMap<String, Int>()
        val albumCounts = HashMap<String, Int>()
        val defaultMaxPerArtist = if (blueprint.intent == "ALBUM") 8 else 2
        val maxPerAlbum = if (blueprint.intent == "ALBUM" || modeFilter == SearchModeFilter.ALBUM) 8 else 2

        val sacredDeityFilter: Pair<Set<String>, List<Regex>>? = if (plan.isSacredSearch) {
            val qLow = blueprint.cleanQuery.lowercase(Locale.US)
            val deityGroups = mapOf(
                "ram" to setOf("ram", "rama", "raghunandan", "ayodhya", "siya", "hanuman", "bajrang"),
                "shiv" to setOf("shiv", "shiva", "mahadev", "bholenath", "shankar", "rudra", "mahakal", "tandav"),
                "ganesh" to setOf("ganesh", "ganesha", "ganpati", "bappa", "gajanana", "vinayak", "vighnaharta"),
                "krishna" to setOf("krishna", "kanha", "govinda", "madhava", "radha", "radhe", "gopala"),
                "devi" to setOf("devi", "durga", "kali", "shakti", "mahishasura", "bhavani", "navratri"),
                "jagannath" to setOf("jagannath", "kalia", "puri", "nilachala")
            )
            val requestedDeities = deityGroups.filterValues { kws -> kws.any { qLow.contains(it) } }.keys
            if (requestedDeities.size == 1) {
                val req = requestedDeities.first()
                val allowedKws = deityGroups[req] ?: emptySet()
                val otherRegexes = deityGroups.filterKeys { it != req }.values.flatten().map { Regex("\\b$it") }
                allowedKws to otherRegexes
            } else null
        } else null

        fun collect(enforceVault: Boolean, enforceStrictCore: Boolean, enforceExcludes: Boolean) {
            for (t in scoredCandidates) {
                if (chosen.size >= targetSize) break
                if (t.id in usedIds || t.id in recentIds) continue
                if (enforceVault && SpotifyPrefsStore.isServedTrack(localVaultIds, t.id, t.name)) continue
                val isTargetArtist = matchedArtistId != null && t.primaryArtistId == matchedArtistId
                val artistCap = if (isTargetArtist || blueprint.intent == "ALBUM") 6 else defaultMaxPerArtist
                if (t.primaryArtistId.isNotBlank() && (artistCounts[t.primaryArtistId] ?: 0) >= artistCap) continue
                val albKey = t.albumName.trim().lowercase(Locale.US)
                if (albKey.length >= 4 && (albumCounts[albKey] ?: 0) >= maxPerAlbum) continue
                if (t.primaryArtistName.trim().lowercase(Locale.US) in mutedArtists) continue
                if (SpotifyPrefsStore.isTrackBanned(context, t.name, t.primaryArtistName)) continue
                if (!MoodDialMatrix.isCleanArtist(t.primaryArtistName)) continue
                if (!MoodDialMatrix.isCleanTrack(t.name, t.durationMs, allowLongPieces = plan.isSacredSearch, allowRemixes = blueprint.allowRemixesMashups, preset = plan.inferredPreset)) continue
                if (!MoodDialMatrix.isGloballyCleanTrack(t.name, t.primaryArtistName, t.albumName, blueprint.wallpaperMood)) continue
                if (!MoodDialMatrix.isArtistGenreGloballyAllowed(artistGenresCache.get(t.primaryArtistId) ?: emptySet())) continue
                if (plan.isSacredSearch && !blueprint.allowRemixesMashups && !MoodDialMatrix.isMorningSacredVerified(t.name, t.primaryArtistName, t.albumName)) continue
                val hay = "${t.name} ${t.primaryArtistName} ${t.albumName}".lowercase(Locale.US)
                if (enforceExcludes && excludeTermsLow.any { ex -> hay.contains(ex) }) continue
                // BeatWall v30.1 — Strict Deity Lock on sacred custom searches (precompiled once above)
                if (enforceExcludes && sacredDeityFilter != null) {
                    val (allowedKws, otherRegexes) = sacredDeityFilter
                    val hitsOther = otherRegexes.any { rx -> rx.containsMatchIn(hay) }
                    val hitsReq = allowedKws.any { kw -> hay.contains(kw) }
                    if (hitsOther && !hitsReq) continue
                }
                if (enforceStrictCore && plan.coreTokens.isNotEmpty() && !isTargetArtist && !blueprint.seedFromNowPlaying) {
                    val hasCore = plan.coreTokens.any { hay.contains(it) }
                    val inRelPlaylist = (playlistMining.trackCoOccurrence[t.id] ?: 0) >= 1
                    if (!hasCore && !inRelPlaylist && t.id !in directBestIds && t.id !in localVaultMatchIds) continue
                }
                val root = MoodDialMatrix.normalizeTitleRoot(t.name)
                if (root.isNotBlank() && root in usedTitleRoots) continue
                chosen.add(t)
                usedIds.add(t.id)
                if (root.isNotBlank()) usedTitleRoots.add(root)
                if (t.primaryArtistId.isNotBlank()) {
                    artistCounts[t.primaryArtistId] = (artistCounts[t.primaryArtistId] ?: 0) + 1
                }
                if (albKey.length >= 4) {
                    albumCounts[albKey] = (albumCounts[albKey] ?: 0) + 1
                }
            }
        }
        collect(enforceVault = true, enforceStrictCore = true, enforceExcludes = true)
        if (chosen.size < 14) collect(enforceVault = false, enforceStrictCore = true, enforceExcludes = true)
        if (chosen.size < 8) collect(enforceVault = false, enforceStrictCore = false, enforceExcludes = true)
        if (chosen.size < 4) collect(enforceVault = false, enforceStrictCore = false, enforceExcludes = false)
        if (chosen.isEmpty()) {
            return@withContext MoodLaunchResult(false, "No matches found for '$cleanQ'")
        }

        // Pass 2 — Groq Tracklist Curator (skipped when network is choked so playback starts fast)
        val curated = if (isNetworkChoked()) chosen else AiDjBrain.curateTracklistWithGroq(context, blueprint, chosen, audioPhysics, isCustomSearch = true)

        // Real DJ Energy-Curve & BPM Sequencing + Zero Back-to-Back Same Artist (28-track full queue)
        val isSleep = SleepFadeController.getRemainingMinutes(context) > 0
        val arced = if (audioPhysics.isEmpty()) curated else ReccoBeatsClient.sequenceDjArc(curated, audioPhysics, blueprint.arcMode, isSleep)
        val spaced = separateAdjacentArtists(arced).take(TARGET_TRACKS_NORMAL).toMutableList()
        // BeatWall v31.1 — Pin exact best_match Track #1 when user searched for a specific song
        val pinCandidate = bestMatchTrack
        if (pinCandidate != null && (blueprint.intent == "TRACK" || modeFilter == SearchModeFilter.SONG || pinCandidate.name.lowercase(Locale.US).contains(blueprint.cleanQuery.lowercase(Locale.US)))) {
            val idx = spaced.indexOfFirst { it.id == pinCandidate.id }
            if (idx > 0) {
                val pinned = spaced.removeAt(idx)
                spaced.add(0, pinned)
            }
        }
        chosen.clear()
        chosen.addAll(spaced)

        for (t in chosen) {
            if (t.name.isNotBlank()) {
                metaCache.put(t.name.trim().lowercase(Locale.US), CachedTrackMeta(t.albumName, t.durationMs, t.primaryArtistId, artistGenresCache.get(t.primaryArtistId) ?: emptySet()))
            }
        }
        if (blueprint.wallpaperMood != null) {
            SpotifyPrefsStore.setActiveMoodId(context, blueprint.wallpaperMood.id)
        }
        if (launchGeneration.get() != myGen) {
            return@withContext MoodLaunchResult(false, "Switched to newer mood")
        }
        val dnaLabel = blueprint.djBadge
        val (playlistId, plErr) = ensureMoodDialPlaylist(context, validToken, dnaLabel)
        if (playlistId.isNullOrBlank()) return@withContext MoodLaunchResult(false, "Playlist error ($plErr)")
        val (replaced, repErr) = replacePlaylistItems(validToken, playlistId, chosen.map { it.uri })
        if (!replaced) return@withContext MoodLaunchResult(false, "Could not queue '$cleanQ' ($repErr)")
        chosen.firstOrNull()?.let { SpotifyPrefsStore.recordOpenerId(context, it.id, it.name) }
        SpotifyPrefsStore.setLastDnaLabel(context, dnaLabel)

        activeCustomRefillQuery = cleanQ
        val queueItems = chosen.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) }
        SpotifyPrefsStore.saveCachedMoodQueue(context, "custom_last", queueItems.map { Triple(it.uri, it.title, it.artist) })
        publishActiveQueue(context, "Up Next · $cleanQ", queueItems, backedByPlaylist = true)
        val contextUri = "spotify:playlist:$playlistId"
        val started = wakeAndPlaySpotifyContext(context, validToken, contextUri, playlistId)
        if (!started) {
            return@withContext MoodLaunchResult(false, "Spotify is asleep — tap Play once or open Spotify", dnaLabel, chosen.size)
        }
        return@withContext MoodLaunchResult(true, "$cleanQ · ${chosen.size} matched tracks", dnaLabel, chosen.size)
        } finally {
            activeRolls.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
    }

    suspend fun triggerMoreLikeThis(context: Context): MoodLaunchResult = withContext(Dispatchers.IO) {
        appCtxRef = context.applicationContext
        val myGen = launchGeneration.incrementAndGet()
        activeRolls.incrementAndGet()
        lastRollStartedAtMs = System.currentTimeMillis()
        try {
        val cur = MediaSessionTracker.getInstance(context).getCurrentState()
        val title = cur?.title?.trim().orEmpty().ifBlank {
            SpotifyPrefsStore.getNowPlayingWidgetTitle(context).orEmpty()
        }
        val artist = cur?.artist?.trim().orEmpty().ifBlank {
            SpotifyPrefsStore.getNowPlayingWidgetArtist(context)
        }
        if (title.isBlank()) {
            return@withContext triggerMood(context, MoodPreset.AUTO_PILOT)
        }
        val shortTitle = if (title.length > 24) title.take(23).trimEnd() + "…" else title
        val pref = SpotifyPrefsStore.getPlayerPref(context)
        val useYt = when (pref) {
            MoodPlayerPref.YT_MUSIC -> true
            MoodPlayerPref.SPOTIFY -> false
            MoodPlayerPref.AUTO -> {
                val pkg = cur?.packageName.orEmpty().ifBlank { SpotifyPrefsStore.getLastPlayerPackage(context) }
                if (!SpotifyPrefsStore.isConnected(context)) true else pkg == PKG_YT_MUSIC
            }
        }

        if (useYt) {
            val resolved = YouTubeMusicResolver.resolveSpecificTrack(context, title, artist)
                ?: return@withContext triggerYouTubeMusicMood(context, MoodPreset.AUTO_PILOT)
            val watchUri = Uri.parse(
                "https://music.youtube.com/watch?v=${resolved.videoId}&list=RDAMVM${resolved.videoId}"
            )
            val warmCtrl = findActiveControllerForPackage(context, PKG_YT_MUSIC)
            if (warmCtrl != null) {
                try {
                    warmCtrl.transportControls.playFromUri(watchUri, null)
                    delay(1400L)
                    val st = findActiveControllerForPackage(context, PKG_YT_MUSIC)?.playbackState?.state
                    if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) {
                        return@withContext MoodLaunchResult(true, "∞ YT Music Radio: $shortTitle", "Radio · $shortTitle", 1)
                    }
                } catch (_: Throwable) {
                }
            }
            val watchIntent = Intent(Intent.ACTION_VIEW, watchUri).apply {
                setPackage(PKG_YT_MUSIC)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val launched = if (!canLaunchForegroundActivity(context)) false else try {
                context.startActivity(watchIntent)
                true
            } catch (_: Throwable) {
                false
            }
            if (launched) {
                delay(1700L)
                val ctrl = findActiveControllerForPackage(context, PKG_YT_MUSIC)
                val st = ctrl?.playbackState?.state
                if (ctrl != null && st != PlaybackState.STATE_PLAYING && st != PlaybackState.STATE_BUFFERING) {
                    try { ctrl.transportControls.play(); delay(450L) } catch (_: Throwable) {}
                }
                val afterSt = findActiveControllerForPackage(context, PKG_YT_MUSIC)?.playbackState?.state
                if (afterSt == PlaybackState.STATE_PLAYING || afterSt == PlaybackState.STATE_BUFFERING) {
                    returnToHomeScreen(context)
                }
                return@withContext MoodLaunchResult(true, "∞ YT Music Radio: $shortTitle", "Radio · $shortTitle", 1)
            }
            return@withContext MoodLaunchResult(false, "Could not launch YT Music Radio")
        }

        // Spotify "More Like This Song" 24-track fresh radio
        if (!SpotifyPrefsStore.isConnected(context)) {
            return@withContext MoodLaunchResult(false, "Connect Spotify in BeatWall Settings first")
        }
        val token = SpotifyAuthManager.getValidAccessToken(context)
            ?: return@withContext MoodLaunchResult(false, "Spotify session expired — reconnect once")

        val primaryArtist = artist.split(",", "&", "feat.", "ft.", "|").firstOrNull().orEmpty().trim()
        val seedQueries = buildList {
            if (primaryArtist.isNotBlank()) {
                add("artist:\"$primaryArtist\"")
            }
            add("$title $primaryArtist".trim())
        }.distinct()
        val radioPlaylistQueries = buildList {
            add("$title $primaryArtist".trim())
            if (primaryArtist.isNotBlank()) add("$primaryArtist best songs")
        }.distinct()

        val mutedArtists = SpotifyPrefsStore.getMutedArtists(context) + SpotifyPrefsStore.getCooledDownArtists(context)
        val localVaultIds = SpotifyPrefsStore.getServedTrackIds(context)
        var recentIds: Set<String> = emptySet()
        var miningRes = PlaylistMiningResult(emptyList(), emptyMap(), emptyMap())
        var rawCandidates: List<SpotifyTrackCandidate> = emptyList()
        coroutineScope {
            val recentDef = async(Dispatchers.IO) { fetchRecentlyPlayedIds(token) }
            val plDef = async(Dispatchers.IO) { mineCommunityPlaylistsWithCoOccurrence(token, radioPlaylistQueries, maxPlaylists = 4) }
            val discogDef = async(Dispatchers.IO) {
                if (primaryArtist.isNotBlank()) fetchArtistDiscographyTracksByName(token, primaryArtist) else emptyList()
            }
            val searchDefs = seedQueries.mapIndexed { idx, q ->
                async(Dispatchers.IO) {
                    val off = if (idx == 0) Random.nextInt(0, 12) else 0
                    val r = searchTracks(token, q, off)
                    if (r.size < 4 && off > 0) r + searchTracks(token, q, 0) else r
                }
            }
            recentIds = recentDef.await()
            miningRes = plDef.await()
            rawCandidates = miningRes.tracks + discogDef.await() + searchDefs.awaitAll().flatten()
        }

        // Rank ∞ Radio candidates by human playlist co-occurrence (collaborative filtering on-device!)
        val rankedRadio = rawCandidates.map { cand ->
            val tCo = miningRes.trackCoOccurrence[cand.id] ?: 0
            val aCo = miningRes.artistCoOccurrence[cand.primaryArtistId] ?: 0
            val score = Random.nextFloat() + (maxOf(0, tCo - 1) * 0.55f) + (if (aCo >= 2) 0.22f else 0f) + (if (tCo >= 1) 0.12f else 0f)
            cand to score
        }.sortedByDescending { it.second }.map { it.first }

        val chosen = ArrayList<SpotifyTrackCandidate>(TARGET_TRACKS_NORMAL)
        val usedTrackIds = HashSet<String>()
        val usedTitleRoots = HashSet<String>()
        val artistCounts = HashMap<String, Int>()
        val curTitleLow = title.lowercase(Locale.US)
        val curTitleRoot = MoodDialMatrix.normalizeTitleRoot(title)
        if (curTitleRoot.isNotBlank()) usedTitleRoots.add(curTitleRoot)

        fun collect(enforceVault: Boolean) {
            for (t in rankedRadio) {
                if (chosen.size >= TARGET_TRACKS_NORMAL) break
                if (t.id in usedTrackIds) continue
                if (t.name.trim().lowercase(Locale.US) == curTitleLow) continue
                if (t.primaryArtistName.trim().lowercase(Locale.US) in mutedArtists) continue
                if (SpotifyPrefsStore.isTrackBanned(context, t.name, t.primaryArtistName)) continue
                if (!MoodDialMatrix.isCleanArtist(t.primaryArtistName)) continue
                if (enforceVault && (t.id in recentIds || SpotifyPrefsStore.isServedTrack(localVaultIds, t.id, t.name))) continue
                if (!MoodDialMatrix.isCleanTrack(t.name, t.durationMs, allowLongPieces = true, allowRemixes = false)) continue
                if (!MoodDialMatrix.isGloballyCleanTrack(t.name, t.primaryArtistName, t.albumName)) continue
                if (!MoodDialMatrix.isArtistGenreGloballyAllowed(artistGenresCache.get(t.primaryArtistId) ?: emptySet())) continue
                if (MoodDialMatrix.detectMicroSlot(context).isSacredLocked && !MoodDialMatrix.isMorningSacredVerified(t.name, t.primaryArtistName, t.albumName)) continue
                val root = MoodDialMatrix.normalizeTitleRoot(t.name)
                if (root.isNotBlank() && root in usedTitleRoots) continue
                val maxPerArtist = if (primaryArtist.isNotBlank() && t.primaryArtistName.equals(primaryArtist, ignoreCase = true)) 3 else 1
                val curCnt = artistCounts[t.primaryArtistId] ?: 0
                if (curCnt >= maxPerArtist) continue
                chosen.add(t)
                usedTrackIds.add(t.id)
                if (root.isNotBlank()) usedTitleRoots.add(root)
                artistCounts[t.primaryArtistId] = curCnt + 1
            }
        }
        collect(enforceVault = true)
        if (chosen.size < 12) collect(enforceVault = false)
        if (chosen.isEmpty()) {
            return@withContext triggerSpotifyMood(context, MoodPreset.AUTO_PILOT)
        }

        for (t in chosen) {
            if (t.name.isNotBlank()) {
                metaCache.put(t.name.trim().lowercase(Locale.US), CachedTrackMeta(t.albumName, t.durationMs, t.primaryArtistId, artistGenresCache.get(t.primaryArtistId) ?: emptySet()))
            }
        }
        if (launchGeneration.get() != myGen) {
            return@withContext MoodLaunchResult(false, "Superseded by newer tap")
        }
        val dnaLabel = "Radio · $shortTitle"
        // BeatWall v28.2 — Zero-Interruption Live Queue Injection when Spotify is currently playing!
        // Keeps the current song playing seamlessly and queues 12 co-occurrence tracks directly behind it.
        val isSpotifyActivelyPlaying = cur?.isPlaying == true &&
            (cur.packageName == PKG_SPOTIFY || cur.packageName.isBlank())
        if (isSpotifyActivelyPlaying) {
            val phoneId = findSmartphoneDeviceId(token)
            if (!phoneId.isNullOrBlank()) {
                val toQueue = chosen.take(12)
                var queuedCount = 0
                val queuedList = ArrayList<SpotifyTrackCandidate>(toQueue.size)
                for (t in toQueue) {
                    if (launchGeneration.get() != myGen) {
                        return@withContext MoodLaunchResult(false, "Superseded by newer tap")
                    }
                    if (enqueueTrackToLiveQueue(token, t.uri, phoneId)) {
                        queuedCount++
                        queuedList.add(t)
                        delay(110L)
                    } else if (queuedCount == 0) {
                        break // Device not accepting live queue — fall back to playlist replace
                    }
                }
                if (queuedCount >= 4) {
                    queuedList.firstOrNull()?.let { SpotifyPrefsStore.recordOpenerId(context, it.id, it.name) }
                    SpotifyPrefsStore.setLastDnaLabel(context, dnaLabel)
                    val queueItems = queuedList.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) }
                    publishActiveQueue(context, "Up Next · ∞ Radio", queueItems, backedByPlaylist = false)
                    return@withContext MoodLaunchResult(
                        true,
                        "∞ Queued $queuedCount similar tracks · Keep listening!",
                        dnaLabel,
                        queuedCount
                    )
                }
            }
        }

        if (launchGeneration.get() != myGen) {
            return@withContext MoodLaunchResult(false, "Superseded by newer tap")
        }
        // Fallback (when Spotify is paused/cold or live-queue unavailable): full 24-track playlist replace + wake
        val (playlistId, plErr) = ensureMoodDialPlaylist(context, token, dnaLabel)
        if (playlistId.isNullOrBlank()) {
            return@withContext MoodLaunchResult(false, "Playlist error ($plErr)")
        }
        val (replaced, repErr) = replacePlaylistItems(token, playlistId, chosen.map { it.uri })
        if (!replaced) {
            return@withContext MoodLaunchResult(false, "Could not load radio ($repErr)")
        }
        chosen.firstOrNull()?.let { SpotifyPrefsStore.recordOpenerId(context, it.id, it.name) }
        SpotifyPrefsStore.setLastDnaLabel(context, dnaLabel)

        val queueItems = chosen.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) }
        publishActiveQueue(context, "Up Next · Radio", queueItems)
        val contextUri = "spotify:playlist:$playlistId"
        val started = wakeAndPlaySpotifyContext(context, token, contextUri, playlistId)
        if (!started) {
            return@withContext MoodLaunchResult(false, "Spotify is asleep — tap Play once or open Spotify", dnaLabel, chosen.size)
        }
        return@withContext MoodLaunchResult(true, "∞ Radio: $shortTitle · ${chosen.size} tracks", dnaLabel, chosen.size)
        } finally {
            activeRolls.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
    }

    private fun fetchCurrentlyPlayingTrackId(token: String): String? {
        val body = apiGet(token, "https://api.spotify.com/v1/me/player/currently-playing") ?: return null
        return try {
            JSONObject(body).optJSONObject("item")?.optString("id", "")?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun triggerYouTubeMusicMood(context: Context, preset: MoodPreset): MoodLaunchResult {
        val autoPilotAiDirective = if (!isNetworkChoked()) {
            AiDjBrain.planMoodDirective(context, preset)
        } else null
        val rawPlan = MoodDialMatrix.buildRollPlan(context, preset)
        val plan = if (autoPilotAiDirective != null && autoPilotAiDirective.extraQueries.isNotEmpty()) {
            val aiSpecs = autoPilotAiDirective.extraQueries.map { q ->
                DiscoveryQuerySpec(
                    query = q,
                    offset = 0,
                    minPop = 15,
                    maxPop = 100,
                    allowLongPieces = rawPlan.allowLongPieces,
                    orbitLabel = "AI DJ",
                    eraLabel = "Live"
                )
            }
            rawPlan.copy(
                queries = (aiSpecs + rawPlan.queries).take(6),
                playlistQueries = (autoPilotAiDirective.extraQueries + rawPlan.playlistQueries).distinct().take(4),
                dnaSummary = if (preset == MoodPreset.AUTO_PILOT) autoPilotAiDirective.djBadge else rawPlan.dnaSummary
            )
        } else rawPlan
        val dna = "YT Music · ${plan.dnaSummary}"
        SpotifyPrefsStore.setLastDnaLabel(context, dna)

        // Step 1: Resolve a real, fresh YouTube Music song videoId (zero API key, zero login)
        val resolved = YouTubeMusicResolver.resolveFreshTrack(context, plan)
        if (resolved != null) {
            val watchUri = Uri.parse(
                "https://music.youtube.com/watch?v=${resolved.videoId}&list=RDAMVM${resolved.videoId}"
            )

            // Tier 1: Warm background MediaController (zero UI switch on YT Music Premium)
            val warmCtrl = findActiveControllerForPackage(context, PKG_YT_MUSIC)
            if (warmCtrl != null) {
                val prevTitle = warmCtrl.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
                val wasPlaying = warmCtrl.playbackState?.state == PlaybackState.STATE_PLAYING
                try {
                    warmCtrl.transportControls.playFromUri(watchUri, null)
                    delay(1500L)
                    val afterCtrl = findActiveControllerForPackage(context, PKG_YT_MUSIC)
                    val afterState = afterCtrl?.playbackState?.state
                    val afterTitle = afterCtrl?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
                    val startedInBg = (afterState == PlaybackState.STATE_PLAYING || afterState == PlaybackState.STATE_BUFFERING) &&
                        (!wasPlaying || (afterTitle.isNotBlank() && afterTitle != prevTitle))
                    if (startedInBg) {
                        return MoodLaunchResult(
                            true,
                            "YT Music Radio: ${resolved.queryUsed} · ${plan.window.label}",
                            dna,
                            1
                        )
                    }
                } catch (_: Throwable) {
                }
            }

            // Tier 2: Direct watch+RDAMVM radio URI into YT Music app (immediately auto-plays song + 50-track radio)
            val watchIntent = Intent(Intent.ACTION_VIEW, watchUri).apply {
                setPackage(PKG_YT_MUSIC)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val launchedWatch = if (!canLaunchForegroundActivity(context)) false else try {
                context.startActivity(watchIntent)
                true
            } catch (_: Throwable) {
                try {
                    val genericWatch = Intent(Intent.ACTION_VIEW, watchUri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(genericWatch)
                    true
                } catch (_: Throwable) {
                    false
                }
            }

            if (launchedWatch) {
                // Gentle auto-play nudge if YT Music opened in paused/stopped state, then return cleanly to Home
                delay(1800L)
                val ctrl = findActiveControllerForPackage(context, PKG_YT_MUSIC)
                val st = ctrl?.playbackState?.state
                if (ctrl != null && st != PlaybackState.STATE_PLAYING && st != PlaybackState.STATE_BUFFERING) {
                    try {
                        ctrl.transportControls.play()
                        delay(500L)
                    } catch (_: Throwable) {
                    }
                }
                val afterSt = findActiveControllerForPackage(context, PKG_YT_MUSIC)?.playbackState?.state
                if (afterSt == PlaybackState.STATE_PLAYING || afterSt == PlaybackState.STATE_BUFFERING) {
                    returnToHomeScreen(context)
                }
                return MoodLaunchResult(
                    true,
                    "YT Music Radio: ${resolved.queryUsed} · ${plan.window.label}",
                    dna,
                    1
                )
            }
        }

        // Tier 3: Offline / fallback if resolver could not reach YouTube Music
        val recentSeeds = SpotifyPrefsStore.getRecentYtSeeds(context)
            .map { it.lowercase(Locale.US) }
            .toSet()
        val freshCandidate = plan.queries
            .map { it.orbitLabel }
            .firstOrNull { it.lowercase(Locale.US) !in recentSeeds }
            ?: plan.queries.firstOrNull()?.orbitLabel
            ?: "Raag Yaman instrumental"
        SpotifyPrefsStore.recordYtSeed(context, freshCandidate)

        val playIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            setPackage(PKG_YT_MUSIC)
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Media.ENTRY_CONTENT_TYPE)
            putExtra(SearchManager.QUERY, freshCandidate)
            putExtra(Intent.EXTRA_TEXT, freshCandidate)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val launched = if (!canLaunchForegroundActivity(context)) false else try {
            context.startActivity(playIntent)
            true
        } catch (_: Throwable) {
            try {
                val enc = URLEncoder.encode(freshCandidate, "UTF-8")
                val fallback = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://music.youtube.com/search?q=$enc")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
                true
            } catch (_: Throwable) {
                false
            }
        }

        return if (launched) {
            MoodLaunchResult(true, "YT Music: $freshCandidate · ${plan.window.label}", dna, 1)
        } else {
            MoodLaunchResult(false, "YouTube Music app not found on device")
        }
    }

    private fun findActiveControllerForPackage(context: Context, pkg: String): MediaController? {
        return try {
            val appCtx = context.applicationContext
            if (!MediaListenerService.isEnabled(appCtx)) return null
            val mgr = appCtx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                ?: return null
            val controllers = mgr.getActiveSessions(MediaListenerService.componentName(appCtx))
            controllers.firstOrNull { it.packageName == pkg }
        } catch (_: Throwable) {
            null
        }
    }

    private fun canLaunchForegroundActivity(context: Context): Boolean {
        if (BeatWallAutoMediaService.isAndroidAutoConnectedNow) return false
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        return pm == null || pm.isInteractive
    }

    private fun returnToHomeScreen(context: Context) {
        if (!canLaunchForegroundActivity(context)) return
        try {
            val home = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(home)
        } catch (_: Throwable) {
        }
    }

    private suspend fun triggerSpotifyMood(context: Context, preset: MoodPreset): MoodLaunchResult {
        val myGen = launchGeneration.incrementAndGet()
        if (!SpotifyPrefsStore.isConnected(context)) {
            return MoodLaunchResult(
                false,
                "Open BeatWall Settings → Spotify MoodDial to connect once"
            )
        }
        appContextRef = context.applicationContext
        // BeatWall v31.5.9 — Instant dead-zone / Spotify-429 cached fallback (< 5 ms, zero wasted AI/API calls)
        val noNetNow = !hasValidatedInternet(context)
        val quotaCooldownNow = !noNetNow && isQuotaExceededCooldown(context)
        if (noNetNow || quotaCooldownNow) {
            val curSlotOff1 = MoodDialMatrix.detectMicroSlot(context)
            val curWin = curSlotOff1.parentWindow
            val cached = SpotifyPrefsStore.getCachedMoodQueue(context, offlineCacheKey(context, preset))
                .filter { MoodDialMatrix.isTrackAllowedForPreset(preset, it.second, it.third, "", curWin, microSlot = curSlotOff1, isCar = isCarRouteNow(context)) }
            val savedPlId = SpotifyPrefsStore.getPlaylistId(context)
            val nowTitleNorm = com.beatwall.lyrics.MediaSessionTracker.getInstance(context)
                .getCurrentState()?.title.orEmpty().trim().lowercase(Locale.US)
            val rotatedCached = if (cached.size > 1) {
                val diff = cached.filter { it.second.trim().lowercase(Locale.US) != nowTitleNorm }.shuffled()
                val same = cached.filter { it.second.trim().lowercase(Locale.US) == nowTitleNorm }
                diff + same
            } else cached
            val fallbackUri = rotatedCached.firstOrNull()?.first?.takeIf { it.isNotBlank() }
                ?: savedPlId.takeIf { it.isNotBlank() }?.let { "spotify:playlist:$it" }
            if (!fallbackUri.isNullOrBlank()) {
                val badgePrefix = if (quotaCooldownNow) "Cached" else "Offline"
                if (rotatedCached.isNotEmpty()) {
                    publishActiveQueue(
                        context,
                        "$badgePrefix · ${preset.shortLabel}",
                        rotatedCached.map { QueueTrackItem(it.first, it.second, it.third) }
                    )
                }
                val switchedViaBrowser = wakeSpotifyViaMediaBrowser(context, fallbackUri, null)
                val reason = if (quotaCooldownNow) "quota429" else "noNet"
                if (switchedViaBrowser) {
                    clearPendingWeakSignalRetry(context)
                    val msg = if (quotaCooldownNow) "Cached Mix (Spotify cooldown) · ${preset.shortLabel}" else "Offline Cache · ${preset.shortLabel}"
                    DriveDiagnosticsLog.record(context, "OFFLINE_FALLBACK", "preset=${preset.shortLabel} tracks=${rotatedCached.size} reason=$reason switched=true", flushNow = true, channel = DiagChannel.BRAIN)
                    return MoodLaunchResult(true, msg, preset.shortLabel, rotatedCached.size)
                }
                if (quotaCooldownNow) {
                    if (sendTargetedMediaPlayButton(context, PKG_SPOTIFY)) {
                        DriveDiagnosticsLog.record(context, "OFFLINE_FALLBACK", "preset=${preset.shortLabel} tracks=${rotatedCached.size} reason=quota429 switched=false", flushNow = true, channel = DiagChannel.BRAIN)
                        return MoodLaunchResult(true, "Spotify cooldown — resumed current track", preset.shortLabel, rotatedCached.size)
                    }
                } else {
                    // BeatWall v31.7.12: Never blindly resume a stale wrong-slot song or fake ok=true!
                    // Arm the ConnectivityManager NetworkCallback watcher to auto-roll fresh the second 5G locks in.
                    armNetworkRecoveryRetry(context, preset)
                    DriveDiagnosticsLog.record(context, "OFFLINE_FALLBACK", "preset=${preset.shortLabel} tracks=${rotatedCached.size} reason=noNet switched=false armedNetWatch=true", flushNow = true, channel = DiagChannel.BRAIN)
                    return MoodLaunchResult(false, "Waiting for 5G — will auto-play as soon as signal returns")
                }
            }
            if (!quotaCooldownNow) {
                armNetworkRecoveryRetry(context, preset)
            }
            return if (quotaCooldownNow) {
                MoodLaunchResult(false, "Spotify rate-limit cooldown active — open Spotify directly or retry later")
            } else {
                MoodLaunchResult(false, "Waiting for 5G — will auto-play as soon as signal returns")
            }
        }
        // BeatWall v31.9: Overlap AI_MOOD_PLAN with AUTH_REFRESH on cold rolls (saves 4-10s on car connect)
        val preAiPlanDef: Deferred<AutoPilotAiDirective?>? =
            if (!hasFreshPreWarm(context, preset) && !isNetworkChoked()) {
                appIoScope.async(Dispatchers.IO) { AiDjBrain.planMoodDirective(context, preset) }
            } else {
                null
            }
        val token = SpotifyAuthManager.getValidAccessToken(context)
        if (token == null) {
            preAiPlanDef?.cancel()
            if (SpotifyAuthManager.lastTokenFailureWasNetwork) {
                val curSlotOff2 = MoodDialMatrix.detectMicroSlot(context)
                val curWin = curSlotOff2.parentWindow
                val cached = SpotifyPrefsStore.getCachedMoodQueue(context, offlineCacheKey(context, preset))
                    .filter { MoodDialMatrix.isTrackAllowedForPreset(preset, it.second, it.third, "", curWin, microSlot = curSlotOff2, isCar = isCarRouteNow(context)) }
                val savedPlId = SpotifyPrefsStore.getPlaylistId(context)
                val nowTitleNorm = com.beatwall.lyrics.MediaSessionTracker.getInstance(context)
                    .getCurrentState()?.title.orEmpty().trim().lowercase(Locale.US)
                val rotatedCached = if (cached.size > 1) {
                    val diff = cached.filter { it.second.trim().lowercase(Locale.US) != nowTitleNorm }.shuffled()
                    val same = cached.filter { it.second.trim().lowercase(Locale.US) == nowTitleNorm }
                    diff + same
                } else cached
                val fallbackUri = rotatedCached.firstOrNull()?.first?.takeIf { it.isNotBlank() }
                    ?: savedPlId.takeIf { it.isNotBlank() }?.let { "spotify:playlist:$it" }
                if (!fallbackUri.isNullOrBlank()) {
                    if (rotatedCached.isNotEmpty()) {
                        publishActiveQueue(
                            context,
                            "Cached · ${preset.shortLabel}",
                            rotatedCached.map { QueueTrackItem(it.first, it.second, it.third) }
                        )
                    }
                    val switchedViaBrowser = wakeSpotifyViaMediaBrowser(context, fallbackUri, null)
                    if (switchedViaBrowser) {
                        clearPendingWeakSignalRetry(context)
                        DriveDiagnosticsLog.record(context, "OFFLINE_FALLBACK", "preset=${preset.shortLabel} tracks=${rotatedCached.size} reason=weakSignal switched=true", flushNow = true, channel = DiagChannel.BRAIN)
                        return MoodLaunchResult(true, "Offline Cache · ${preset.shortLabel}", preset.shortLabel, rotatedCached.size)
                    }
                    armNetworkRecoveryRetry(context, preset)
                    DriveDiagnosticsLog.record(context, "OFFLINE_FALLBACK", "preset=${preset.shortLabel} tracks=${rotatedCached.size} reason=weakSignal switched=false armedNetWatch=true", flushNow = true, channel = DiagChannel.BRAIN)
                    return MoodLaunchResult(false, "Waiting for 5G — will auto-play as soon as signal returns")
                }
                armNetworkRecoveryRetry(context, preset)
                return MoodLaunchResult(false, "Waiting for 5G — will auto-play as soon as signal returns")
            }
            DriveDiagnosticsLog.record(context, "AUTH_EXPIRED", "preset=${preset.shortLabel} token=null", flushNow = true, channel = DiagChannel.BRAIN)
            return MoodLaunchResult(false, "Spotify session expired — reconnect once in BeatWall Settings")
        }

        activeCustomRefillQuery = null
        clearPendingWeakSignalRetry(context, resetAttempts = true)
        SpotifyPrefsStore.recordMoodUsage(context, preset.id)
        // BeatWall v29.0 — Sub-Second Instant Launch from 3-Mood Standby Pre-Warm Cache!
        lastLiveRollAtMs = System.currentTimeMillis()
        val curPureExplorer = SpotifyPrefsStore.isPureExplorer(context)
        val curIsCarRoute = SpotifyPrefsStore.getRecentAudioRouteContext(context) == "CAR"
        val curWindowName = MoodDialMatrix.detectMicroSlot(context).name
        val readyWarm = loadPreWarmedRoll(context, preset.id)
        val routeCompatible = (readyWarm != null) && (
            readyWarm.isCarRoute == curIsCarRoute ||
                curWindowName != MicroSlot.DEEP_NIGHT_SLEEP.name
        )
        if (readyWarm != null &&
            readyWarm.presetId == preset.id &&
            readyWarm.pureExplorer == curPureExplorer &&
            routeCompatible &&
            readyWarm.windowName == curWindowName &&
            readyWarm.tracks.isNotEmpty() &&
            System.currentTimeMillis() - readyWarm.createdAtMs < PREWARM_TTL_MS
        ) {
            preAiPlanDef?.cancel()
            val orderedWarm = applyFreshOpenerRule(context, readyWarm.tracks, curIsCarRoute)
            for (t in orderedWarm) {
                if (t.name.isNotBlank()) {
                    metaCache.put(t.name.trim().lowercase(Locale.US), CachedTrackMeta(t.albumName, t.durationMs, t.primaryArtistId, artistGenresCache.get(t.primaryArtistId) ?: emptySet()))
                }
            }
            val (plId, plErr) = ensureMoodDialPlaylist(context, token, readyWarm.dnaSummary)
            if (!plId.isNullOrBlank()) {
                val (repOk, _) = replacePlaylistItems(token, plId, orderedWarm.map { it.uri })
                if (repOk) {
                    // v31.9.1: Only consume pre-warm cache AFTER playlist replace succeeds so NET_RECOVERY can reuse it on Wi-Fi->5G drops
                    preWarmedRolls.remove(preset.id)
                    SpotifyPrefsStore.clearPreWarmedRollJson(context, preset.id)
                    orderedWarm.firstOrNull()?.let { SpotifyPrefsStore.recordOpenerId(context, it.id, it.name) }
                    val qItems = orderedWarm.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) }
                    SpotifyPrefsStore.saveCachedMoodQueue(context, offlineCacheKey(context, preset), qItems.map { Triple(it.uri, it.title, it.artist) })
                    publishActiveQueue(context, "Up Next · ${preset.shortLabel}", qItems)
                    SpotifyPrefsStore.setLastDnaLabel(context, "${readyWarm.dnaSummary}${readyWarm.sleepNote}")
                    if (readyWarm.aiNote.isNotBlank()) {
                        SpotifyPrefsStore.setLastAiCurateReason(context, preset.shortLabel, readyWarm.aiNote)
                    }
                    val startedWarm = wakeAndPlaySpotifyContext(context, token, "spotify:playlist:$plId", plId)
                    scheduleBackgroundPreWarm(context, delayMs = 15_000L)
                    if (startedWarm) {
                        return MoodLaunchResult(
                            true,
                            "⚡ ${orderedWarm.size} instant tracks · ${readyWarm.dnaSummary}${readyWarm.sleepNote}",
                            readyWarm.dnaSummary,
                            orderedWarm.size
                        )
                    }
                    return MoodLaunchResult(
                        false,
                        "Spotify is asleep — tap Play once or open Spotify",
                        readyWarm.dnaSummary,
                        orderedWarm.size
                    )
                }
            }
        }

        // BeatWall v31.5: Start Spotify search immediately and run AI Mood Directive in PARALLEL!
        val rawPlan = MoodDialMatrix.buildRollPlan(context, preset)
        var plan = rawPlan
        var autoPilotAiDirective: AutoPilotAiDirective? = null
        val isCarRoute = SpotifyPrefsStore.getRecentAudioRouteContext(context) == "CAR"
        val targetCount = if (plan.window == CircadianWindow.SLEEP_SANCTUARY && preset == MoodPreset.AUTO_PILOT && !isCarRoute) {
            TARGET_TRACKS_SLEEP
        } else {
            TARGET_TRACKS_NORMAL
        }
        val pureExplorer = SpotifyPrefsStore.isPureExplorer(context)
        val localVaultIds = SpotifyPrefsStore.getServedTrackIds(context)
        val mutedArtists = SpotifyPrefsStore.getMutedArtists(context) + SpotifyPrefsStore.getCooledDownArtists(context)
        val lovedArtists: Map<String, Int> = SpotifyPrefsStore.getLovedArtistWeights(context)

        // Step 1: BeatWall v28.1 — Dec 2026 Full Personal-Tier Spotify Brain:
        // (1) Recently Played Exclusions (2) 250-Track Liked Library (3) Full Taste Graph (Followed + Top Artists/Tracks + Saved Albums + User Playlists)
        // (4) Human-Curated Community Playlists w/ Co-Occurrence Scoring (/items first) (5) Artist Discography Mining (/artists/{id}/albums + batch /albums) + Balanced Search
        val artistQueryNames = plan.queries.mapNotNull { spec ->
            val m = Regex("artist:\"([^\"]+)\"").find(spec.query)
            m?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
        }.distinct().take(1)

        var recentIds: Set<String> = emptySet()
        var likedTracks: List<SpotifyTrackCandidate> = emptyList()
        var tasteProfile = cachedTasteProfile ?: UserTasteProfile(emptySet(), emptyList())
        if (cachedTasteProfile == null || System.currentTimeMillis() - cachedTasteAtMs >= TASTE_CACHE_MS) {
            // Warm heavy 8-call Taste Graph in background so it never stalls the active tap or triggers 429s
            appIoScope.launch { try { fetchUserTasteProfileCached(token) } catch (_: Throwable) {} }
        }
        var miningRes = PlaylistMiningResult(emptyList(), emptyMap(), emptyMap())
        val collectedDiscog = java.util.Collections.synchronizedList(ArrayList<SpotifyTrackCandidate>())
        val collectedAlbums = java.util.Collections.synchronizedList(ArrayList<SpotifyTrackCandidate>())
        val collectedSearch = java.util.Collections.synchronizedList(ArrayList<SpotifyTrackCandidate>())
        val curMicroSlot = MoodDialMatrix.detectMicroSlot(context)
        val albumSeedQueries = MoodDialMatrix.albumQueriesForPreset(preset, curMicroSlot).shuffled().take(1)

        // BeatWall v31.1 — 4-Channel Living Discovery under Priority Semaphore(6) Sliding Window
        val sem = Semaphore(6)
        val moodFetchTimeoutMs = if (isNetworkChoked()) 4_500L else 2_800L
        withTimeoutOrNull(moodFetchTimeoutMs) {
            coroutineScope {
                val recentDef = async(Dispatchers.IO) { sem.withPermit { recentIds = fetchRecentlyPlayedIds(token) } }
                val likedDef = async(Dispatchers.IO) { sem.withPermit { likedTracks = fetchLikedTracksCached(context, token) } }
                val communityDef = async(Dispatchers.IO) {
                    miningRes = mineCommunityPlaylistsWithCoOccurrence(token, plan.playlistQueries, maxPlaylists = 3, presetFilter = preset, isMorningSacred = (plan.window == CircadianWindow.DAWN_WAKEUP || plan.window == CircadianWindow.MORNING_FOCUS), sem = sem)
                }
                val albumDefs = albumSeedQueries.map { albQ ->
                    async(Dispatchers.IO) { sem.withPermit { collectedAlbums.addAll(searchAlbumsAndFetchTracks(token, albQ, limit = 2)) } }
                }
                val artistDiscogDefs = artistQueryNames.map { aName ->
                    async(Dispatchers.IO) { sem.withPermit { collectedDiscog.addAll(fetchArtistDiscographyTracksByName(token, aName)) } }
                }
                // Parallel AI Mood Planner (all 16 moods): fires its 2 extra AI queries immediately upon return!
                val aiPlanDef = async(Dispatchers.IO) {
                    val dir = if (preAiPlanDef != null) {
                        preAiPlanDef.await()
                    } else if (!isNetworkChoked()) {
                        AiDjBrain.planMoodDirective(context, preset)
                    } else {
                        null
                    }
                    autoPilotAiDirective = dir
                    if (dir != null && dir.extraQueries.isNotEmpty()) {
                        coroutineScope {
                            dir.extraQueries.take(2).map { aiQ ->
                                async(Dispatchers.IO) {
                                    sem.withPermit {
                                        collectedSearch.addAll(searchTracks(token, aiQ, 0))
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                }
                val searchDefs = plan.queries.map { spec ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            val primary = searchTracks(token, spec.query, spec.offset)
                            val res = if (primary.size < 3 && spec.offset > 0) {
                                primary + searchTracks(token, spec.query, 0)
                            } else {
                                primary
                            }
                            collectedSearch.addAll(res)
                        }
                    }
                }
                recentDef.await()
                likedDef.await()
                communityDef.await()
                albumDefs.awaitAll()
                artistDiscogDefs.awaitAll()
                searchDefs.awaitAll()
                aiPlanDef.await()
            }
        }
        autoPilotAiDirective?.let { dir ->
            if (preset == MoodPreset.AUTO_PILOT && dir.djBadge.isNotBlank()) {
                plan = plan.copy(dnaSummary = dir.djBadge)
            }
        }
        if (launchGeneration.get() != myGen) {
            return MoodLaunchResult(false, "Switched to newer mood")
        }
        val verifiedSourceIds: Set<String> = (miningRes.tracks + collectedAlbums.toList()).map { it.id }.toHashSet()
        val rawCandidates: List<SpotifyTrackCandidate> = miningRes.tracks + collectedAlbums.toList() + collectedDiscog.toList() + collectedSearch.toList()

        // Batch-fetch real Spotify artist genres[] (capped at 1.8s so playback stays snappy)
        val candidateArtistIds = rawCandidates.map { it.primaryArtistId }.distinct().take(100)
        withTimeoutOrNull(1_000L) { fetchArtistGenresBatch(token, candidateArtistIds) }

        val personalAffinityArtists = tasteProfile.affinityArtistNames
        val combinedPersonalLibrary = (likedTracks + tasteProfile.personalTracks).distinctBy { it.id }
        val likedIds = likedTracks.map { it.id }.toSet()
        val hardExclude = HashSet<String>(recentIds.size + localVaultIds.size + likedIds.size)
        hardExclude.addAll(recentIds)
        hardExclude.addAll(localVaultIds)
        if (pureExplorer) {
            hardExclude.addAll(likedIds)
        }

        // Step 2: BeatWall v28.1 — Co-Occurrence + Real Genre Shield + Per-Bucket Quota 3-Tier Engine
        val usedTrackIds = HashSet<String>()
        val usedTitleRoots = HashSet<String>()
        val artistUseCounts = HashMap<String, Int>()
        val albumUseCounts = HashMap<String, Int>()
        val bucketUseCounts = HashMap<String, Int>()
        val maxPerArtist = when (preset) {
            MoodPreset.SAMBALPURI, MoodPreset.ODIA, MoodPreset.SACRED, MoodPreset.SHAKTI_TANDAV, MoodPreset.VEDIC_MANTRAS, MoodPreset.CLASSICAL -> 3
            MoodPreset.SOUTH_FOLK, MoodPreset.MONSOON_DRIVE, MoodPreset.MASHUPS -> 2
            else -> 1
        }
        val maxPerBucket = MoodDialMatrix.maxPerBucketForPreset(preset, targetCount)

        fun bucketOf(t: SpotifyTrackCandidate): String =
            MoodDialMatrix.classifyTrackBucket(preset, t.name, t.primaryArtistName, t.albumName)

        fun recordUsed(t: SpotifyTrackCandidate) {
            usedTrackIds.add(t.id)
            val root = MoodDialMatrix.normalizeTitleRoot(t.name)
            if (root.isNotBlank()) usedTitleRoots.add(root)
            artistUseCounts[t.primaryArtistId] = (artistUseCounts[t.primaryArtistId] ?: 0) + 1
            val albKey = t.albumName.trim().lowercase(Locale.US)
            if (albKey.length >= 4) albumUseCounts[albKey] = (albumUseCounts[albKey] ?: 0) + 1
            val bkt = bucketOf(t)
            bucketUseCounts[bkt] = (bucketUseCounts[bkt] ?: 0) + 1
        }

        fun isEligible(t: SpotifyTrackCandidate, enforceLocalVault: Boolean, enforceBucketCap: Boolean): Boolean {
            if (t.id in usedTrackIds) return false
            if ((artistUseCounts[t.primaryArtistId] ?: 0) >= maxPerArtist) return false
            val albKey = t.albumName.trim().lowercase(Locale.US)
            val albumCap = if (enforceBucketCap) 1 else 2
            if (albKey.length >= 4 && (albumUseCounts[albKey] ?: 0) >= albumCap) return false
            if (enforceBucketCap && (bucketUseCounts[bucketOf(t)] ?: 0) >= maxPerBucket) return false
            if (t.primaryArtistName.trim().lowercase(Locale.US) in mutedArtists) return false
            if (!MoodDialMatrix.isCleanArtist(t.primaryArtistName)) return false
            if (t.id in recentIds) return false
            if (enforceLocalVault && SpotifyPrefsStore.isServedTrack(hardExclude, t.id, t.name)) return false
            if (!MoodDialMatrix.isCleanTrack(t.name, t.durationMs, plan.allowLongPieces, plan.allowRemixes, preset)) return false
            if (!MoodDialMatrix.isTrackAllowedForPreset(preset, t.name, t.primaryArtistName, t.albumName, plan.window, fromVerifiedSource = (t.id in verifiedSourceIds), microSlot = plan.microSlot, isCar = curIsCarRoute, isRain = plan.isRain)) return false
            val aGenres = artistGenresCache.get(t.primaryArtistId) ?: emptySet()
            if (!MoodDialMatrix.isArtistGenreAllowedForPreset(preset, aGenres)) return false
            val root = MoodDialMatrix.normalizeTitleRoot(t.name)
            if (root.isNotBlank() && root in usedTitleRoots) return false
            return true
        }

        fun rankCandidates(list: List<SpotifyTrackCandidate>): List<SpotifyTrackCandidate> {
            return list.map { cand: SpotifyTrackCandidate ->
                val aKey = cand.primaryArtistName.trim().lowercase(Locale.US)
                val loveWeight: Int = lovedArtists[aKey] ?: 0
                val tasteBonus = if (aKey in personalAffinityArtists) 0.28f else 0f
                val tCo = miningRes.trackCoOccurrence[cand.id] ?: 0
                val aCo = miningRes.artistCoOccurrence[cand.primaryArtistId] ?: 0
                val coOccBonus = (maxOf(0, tCo - 1) * 0.38f) + (if (aCo >= 2) 0.16f else 0f) + (if (tCo >= 1) 0.12f else 0f)
                val popBonus = (cand.popularity.coerceIn(0, 100) / 250f)
                val lblBonus = labelBoostFor(cand.albumName, 0.25f)
                cand to ((Random.nextFloat() * 0.45f) + (loveWeight.toFloat() * 0.18f) + tasteBonus + coOccBonus + popBonus + lblBonus)
            }.sortedByDescending { it.second }.map { it.first }
        }

        val jewelsPool = ArrayList<SpotifyTrackCandidate>()
        val freshPool = ArrayList<SpotifyTrackCandidate>()
        val gemsPool = ArrayList<SpotifyTrackCandidate>()
        val favPool = ArrayList<SpotifyTrackCandidate>()

        val aiHeadroomTarget = if (SpotifyPrefsStore.isAiDjEnabled(context) && !isNetworkChoked()) minOf(32, targetCount + 12) else targetCount
        val targetJewels = maxOf(4, (aiHeadroomTarget * 40) / 100)
        val targetFresh = maxOf(4, (aiHeadroomTarget * 35) / 100)
        val targetGems = maxOf(3, aiHeadroomTarget - targetJewels - targetFresh)

        // 2a. Genre-matched personal favorites from Liked Songs + Top Tracks + Saved Albums + User Playlists
        if (!pureExplorer && combinedPersonalLibrary.isNotEmpty()) {
            val matchedFavs = combinedPersonalLibrary.filter { fg ->
                fg.id !in recentIds &&
                    !SpotifyPrefsStore.isTrackBanned(context, fg.name, fg.primaryArtistName) &&
                    fg.primaryArtistName.trim().lowercase(Locale.US) !in mutedArtists &&
                    MoodDialMatrix.isCleanArtist(fg.primaryArtistName) &&
                    MoodDialMatrix.isCleanTrack(fg.name, fg.durationMs, plan.allowLongPieces, plan.allowRemixes, preset) &&
                    MoodDialMatrix.isTrackAllowedForPreset(preset, fg.name, fg.primaryArtistName, fg.albumName, plan.window, microSlot = plan.microSlot, isCar = curIsCarRoute, isRain = plan.isRain) &&
                    MoodDialMatrix.doesTrackMatchMood(preset, fg.name, fg.primaryArtistName, fg.albumName)
            }.shuffled().take(4)
            for (fg in matchedFavs) {
                val root = MoodDialMatrix.normalizeTitleRoot(fg.name)
                if (fg.id !in usedTrackIds &&
                    (root.isBlank() || root !in usedTitleRoots) &&
                    (artistUseCounts[fg.primaryArtistId] ?: 0) < maxPerArtist &&
                    (bucketUseCounts[bucketOf(fg)] ?: 0) < maxPerBucket
                ) {
                    favPool.add(fg)
                    recordUsed(fg)
                }
            }
        }

        // 2b. BeatWall v28.1 — Relative-Percentile 3-Tier Partitioning w/ Genre Shield & Bucket Quotas
        val validCandidates = rawCandidates.filter {
            !SpotifyPrefsStore.isTrackBanned(context, it.name, it.primaryArtistName) &&
                MoodDialMatrix.isCleanArtist(it.primaryArtistName) &&
                MoodDialMatrix.isTrackAllowedForPreset(preset, it.name, it.primaryArtistName, it.albumName, plan.window, fromVerifiedSource = (it.id in verifiedSourceIds), microSlot = plan.microSlot, isCar = curIsCarRoute, isRain = plan.isRain) &&
                MoodDialMatrix.isArtistGenreAllowedForPreset(preset, artistGenresCache.get(it.primaryArtistId) ?: emptySet())
        }
        val popsSorted = validCandidates.map { it.popularity }.sorted()
        val jewelFloor = if (popsSorted.size >= 5) popsSorted[(popsSorted.size * 60) / 100] else 35
        val freshFloor = if (popsSorted.size >= 5) popsSorted[(popsSorted.size * 25) / 100] else 18

        val rankedAll = rankCandidates(validCandidates)
        fun fillTiers(enforceLocalVault: Boolean, enforceBucketCap: Boolean) {
            for (t in rankedAll) {
                if (jewelsPool.size + freshPool.size + gemsPool.size + favPool.size >= aiHeadroomTarget) break
                if (!isEligible(t, enforceLocalVault, enforceBucketCap)) continue
                when {
                    t.popularity >= jewelFloor && jewelsPool.size < targetJewels -> {
                        jewelsPool.add(t)
                        recordUsed(t)
                    }
                    t.popularity >= freshFloor && freshPool.size < targetFresh -> {
                        freshPool.add(t)
                        recordUsed(t)
                    }
                    gemsPool.size < targetGems -> {
                        gemsPool.add(t)
                        recordUsed(t)
                    }
                }
            }
            // Top-up any remaining slots from eligible candidates regardless of popularity bucket
            for (t in rankedAll) {
                if (jewelsPool.size + freshPool.size + gemsPool.size + favPool.size >= aiHeadroomTarget) break
                if (!isEligible(t, enforceLocalVault, enforceBucketCap)) continue
                when {
                    jewelsPool.size < targetJewels -> jewelsPool.add(t)
                    freshPool.size < targetFresh -> freshPool.add(t)
                    else -> gemsPool.add(t)
                }
                recordUsed(t)
            }
        }

        fillTiers(enforceLocalVault = true, enforceBucketCap = true)
        if (jewelsPool.size + freshPool.size + gemsPool.size + favPool.size < minOf(targetCount, 14)) {
            fillTiers(enforceLocalVault = false, enforceBucketCap = true)
        }
        if (jewelsPool.size + freshPool.size + gemsPool.size + favPool.size < minOf(targetCount, 10)) {
            fillTiers(enforceLocalVault = false, enforceBucketCap = false)
        }

        // Step 3: BeatWall v28.1 — Bucket-Aware Round-Robin DJ Sequencing
        // Opens with highest-hook Jewel/Favorite, then interleaves across deity/language buckets so no two same-bucket tracks clump
        val preWeave = ArrayList<SpotifyTrackCandidate>(targetCount)
        val qJewels = ArrayDeque(jewelsPool.sortedByDescending { it.popularity })
        val qFresh = ArrayDeque(freshPool.shuffled())
        val qGems = ArrayDeque(gemsPool.shuffled())
        val qFavs = ArrayDeque(favPool.shuffled())

        if (qJewels.isNotEmpty()) preWeave.add(qJewels.removeFirst())
        else if (qFavs.isNotEmpty()) preWeave.add(qFavs.removeFirst())

        while (preWeave.size < aiHeadroomTarget && (qJewels.isNotEmpty() || qFresh.isNotEmpty() || qGems.isNotEmpty() || qFavs.isNotEmpty())) {
            if (qFresh.isNotEmpty() && preWeave.size < aiHeadroomTarget) preWeave.add(qFresh.removeFirst())
            if (qJewels.isNotEmpty() && preWeave.size < aiHeadroomTarget) preWeave.add(qJewels.removeFirst())
            if (qGems.isNotEmpty() && preWeave.size < aiHeadroomTarget) preWeave.add(qGems.removeFirst())
            if (qFavs.isNotEmpty() && preWeave.size < aiHeadroomTarget) preWeave.add(qFavs.removeFirst())
            if (qFresh.isNotEmpty() && preWeave.size < aiHeadroomTarget) preWeave.add(qFresh.removeFirst())
        }

        val chosen = ArrayList<SpotifyTrackCandidate>(targetCount)
        if (preWeave.isNotEmpty()) {
            val hook = preWeave.first()
            val rest = preWeave.drop(1)
            val grouped = LinkedHashMap<String, ArrayDeque<SpotifyTrackCandidate>>()
            for (t in rest) {
                grouped.getOrPut(bucketOf(t)) { ArrayDeque() }.addLast(t)
            }
            if (grouped.size <= 1) {
                chosen.addAll(preWeave)
            } else {
                chosen.add(hook)
                val hookBucket = bucketOf(hook)
                val bucketKeys = grouped.keys.filter { it != hookBucket }.shuffled().toMutableList()
                if (hookBucket in grouped) bucketKeys.add(hookBucket)
                while (chosen.size < preWeave.size) {
                    var addedInRound = false
                    for (key in bucketKeys) {
                        val dq = grouped[key] ?: continue
                        if (dq.isNotEmpty()) {
                            chosen.add(dq.removeFirst())
                            addedInRound = true
                            if (chosen.size >= preWeave.size) break
                        }
                    }
                    if (!addedInRound) break
                }
            }
            if (chosen.size >= 4 && !isNetworkChoked()) {
                val moodPhys = ReccoBeatsClient.fetchAudioFeaturesBatch(chosen.map { it.id }, timeoutMs = 1_200)
                val arcForPreset = when (preset) {
                    MoodPreset.SOOTHING, MoodPreset.UNPLUGGED -> DjArcMode.WIND_DOWN
                    MoodPreset.ENERGETIC, MoodPreset.DJ_EDM, MoodPreset.MASHUPS, MoodPreset.SHAKTI_TANDAV, MoodPreset.VEDIC_MANTRAS, MoodPreset.SAMBALPURI -> DjArcMode.BUILD_PEAK
                    else -> DjArcMode.CRUISE
                }
                val isSleepActive = SleepFadeController.getRemainingMinutes(context) > 0 ||
                    (plan.window == CircadianWindow.SLEEP_SANCTUARY && preset == MoodPreset.AUTO_PILOT && !isCarRoute)
                val gated = enforceEnergyPhysicsGate(context, chosen, moodPhys, preset, isSleepActive)
                val moodBp = DjSearchBlueprint(
                    rawQuery = "${preset.shortLabel} (${plan.dnaSummary})",
                    cleanQuery = preset.shortLabel,
                    intent = "VIBE",
                    spotifyOperatorQueries = emptyList(),
                    spotifyBroadQueries = emptyList(),
                    ytMusicQuery = preset.shortLabel,
                    allowRemixesMashups = plan.allowRemixes,
                    excludeTerms = autoPilotAiDirective?.excludeTerms ?: emptyList(),
                    targetEnergy = autoPilotAiDirective?.targetEnergy,
                    targetBpm = autoPilotAiDirective?.targetBpm,
                    arcMode = arcForPreset,
                    wallpaperMood = preset,
                    djBadge = plan.dnaSummary,
                    needsGroqPass2 = true,
                    sourceTier = if (autoPilotAiDirective != null) "AI-DJ" else "MoodDial"
                )
                val isMorningSacredSlot = (plan.window == CircadianWindow.DAWN_WAKEUP || plan.window == CircadianWindow.MORNING_FOCUS)
                val curated = AiDjBrain.curateTracklistWithGroq(context, moodBp, gated, moodPhys, isMorningSacred = isMorningSacredSlot)
                val arced = ReccoBeatsClient.sequenceDjArc(curated, moodPhys, arcForPreset, isSleepActive)
                val isMultiLangSlot = preset == MoodPreset.AUTO_PILOT && !plan.microSlot.isSacredLocked &&
                    plan.microSlot != MicroSlot.EVENING_SAMBALPURI_5PM && !isSleepActive
                val varied = if (isMultiLangSlot) interleaveLanguageBuckets(arced) else arced
                val spaced = applyFreshOpenerRule(context, separateAdjacentArtists(varied), curIsCarRoute).take(targetCount)
                chosen.clear()
                chosen.addAll(spaced)
            } else if (chosen.size >= 3) {
                val spaced = applyFreshOpenerRule(context, separateAdjacentArtists(chosen), curIsCarRoute).take(targetCount)
                chosen.clear()
                chosen.addAll(spaced)
            }
            // BeatWall v31.8.1 — Deterministic Fierce Vedic Stotram Track #1 Opener Pin (works even when Groq Pass 2 is offline or after BUILD_PEAK sorting!)
            val needsFierceVedicOpener = preset == MoodPreset.VEDIC_MANTRAS ||
                (preset == MoodPreset.AUTO_PILOT && plan.microSlot == MicroSlot.MORNING_SHAKTI_8AM && curIsCarRoute)
            if (needsFierceVedicOpener && chosen.size >= 2 && !MoodDialMatrix.isFierceVedicStotram(chosen[0].name, chosen[0].primaryArtistName, chosen[0].albumName)) {
                val fierceIdx = chosen.indexOfFirst { MoodDialMatrix.isFierceVedicStotram(it.name, it.primaryArtistName, it.albumName) }
                if (fierceIdx > 0) {
                    val opener = chosen.removeAt(fierceIdx)
                    chosen.add(0, opener)
                }
            }
            chosen.firstOrNull()?.let { SpotifyPrefsStore.recordOpenerId(context, it.id, it.name) }
        }

        if (chosen.isEmpty()) {
            DriveDiagnosticsLog.record(
                context,
                "POOL_EMPTY",
                "preset=${preset.shortLabel} raw=${rawCandidates.size} netChoked=${isNetworkChoked()} quota429=${isQuotaExceededCooldown()} slot=${plan.window.name}",
                channel = DiagChannel.BRAIN
            )
            val cached = SpotifyPrefsStore.getCachedMoodQueue(context, offlineCacheKey(context, preset))
                .filter { MoodDialMatrix.isTrackAllowedForPreset(preset, it.second, it.third, "", plan.window, microSlot = plan.microSlot, isCar = curIsCarRoute, isRain = plan.isRain) }
            if (cached.isNotEmpty()) {
                val cachedItems = cached.map { QueueTrackItem(it.first, it.second, it.third) }
                val savedPlId = SpotifyPrefsStore.getPlaylistId(context)
                if (savedPlId.isNotBlank()) {
                    val rotated = if (cachedItems.size > 2) listOf(cachedItems.first()) + cachedItems.drop(1).shuffled() else cachedItems
                    val (repOk, _) = replacePlaylistItems(token, savedPlId, rotated.map { it.uri })
                    publishActiveQueue(context, "Up Next · ${preset.shortLabel}", rotated)
                    SpotifyPrefsStore.setLastDnaLabel(context, plan.dnaSummary)
                    val ctxUri = "spotify:playlist:$savedPlId"
                    wakeAndPlaySpotifyContext(context, token, ctxUri, savedPlId)
                    val note = if (repOk) "Cached Mix" else "Offline Resume"
                    return MoodLaunchResult(true, "$note · ${preset.shortLabel}", plan.dnaSummary, rotated.size)
                }
            }
            return MoodLaunchResult(
                false,
                "No fresh tracks returned right now — tap again to roll a new orbit",
                plan.dnaSummary
            )
        }

        // Cache exact album & duration metadata for BeatWall v21.5 word-by-word lyrics boost
        for (t in chosen) {
            if (t.name.isNotBlank()) {
                metaCache.put(t.name.trim().lowercase(Locale.US), CachedTrackMeta(t.albumName, t.durationMs, t.primaryArtistId, artistGenresCache.get(t.primaryArtistId) ?: emptySet()))
            }
        }

        val ordered = chosen

        // Step 4: Reuse or create single private "BeatWall MoodDial" playlist using 2026 /me/playlists endpoint
        if (launchGeneration.get() != myGen) {
            return MoodLaunchResult(false, "Switched to newer mood")
        }
        val (playlistId, plErr) = ensureMoodDialPlaylist(context, token, plan.dnaSummary)
        if (playlistId.isNullOrBlank()) {
            return MoodLaunchResult(false, "Playlist error ($plErr) — tap Test Connection once")
        }

        val (replaced, repErr) = replacePlaylistItems(token, playlistId, ordered.map { it.uri })
        if (!replaced) {
            val is429 = repErr.contains("429") || isQuotaExceededCooldown(context)
            if (is429) {
                val cached429 = SpotifyPrefsStore.getCachedMoodQueue(context, offlineCacheKey(context, preset))
                    .filter { MoodDialMatrix.isTrackAllowedForPreset(preset, it.second, it.third, "", plan.window, microSlot = plan.microSlot, isCar = curIsCarRoute, isRain = plan.isRain) }
                val uri429 = cached429.shuffled().firstOrNull()?.first?.takeIf { it.isNotBlank() }
                    ?: "spotify:playlist:$playlistId"
                if (wakeSpotifyViaMediaBrowser(context, uri429, null)) {
                    DriveDiagnosticsLog.record(context, "OFFLINE_FALLBACK", "preset=${preset.shortLabel} tracks=${cached429.size} reason=quota429_postReplace switched=true", flushNow = true, channel = DiagChannel.BRAIN)
                    return MoodLaunchResult(true, "Cached Mix (Spotify cooldown) · ${preset.shortLabel}", plan.dnaSummary, cached429.size)
                }
                return MoodLaunchResult(false, "Spotify rate-limit cooldown — try again shortly")
            }
            // BeatWall v31.7.12: Mid-roll Wi-Fi -> 5G drop during playlist replace — do NOT resume stale afternoon playlist!
            armNetworkRecoveryRetry(context, preset)
            DriveDiagnosticsLog.record(context, "OFFLINE_FALLBACK", "preset=${preset.shortLabel} tracks=${ordered.size} reason=replaceNetDrop switched=false err=$repErr armedNetWatch=true", flushNow = true, channel = DiagChannel.BRAIN)
            return MoodLaunchResult(false, "Signal dropped mid-roll — will auto-play when 5G settles")
        }

        // BeatWall v31.0: Real-Play History — unplayed queued tracks are NOT burned on launch (MediaSessionTracker records actually-played tracks).
        val queueItems = ordered.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) }
        SpotifyPrefsStore.saveCachedMoodQueue(context, offlineCacheKey(context, preset), queueItems.map { Triple(it.uri, it.title, it.artist) })
        publishActiveQueue(context, "Up Next · ${preset.shortLabel}", queueItems)
        val sleepNote = if (targetCount == TARGET_TRACKS_SLEEP) " · ~35m Sleep Arc" else ""
        SpotifyPrefsStore.setLastDnaLabel(context, "${plan.dnaSummary}$sleepNote")

        // Step 5: BeatWall v27.2 — True Background BAL-Bypass 5-Step Spotify Wake & Auto-Play
        val contextUri = "spotify:playlist:$playlistId"
        val started = wakeAndPlaySpotifyContext(context, token, contextUri, playlistId)
        if (!started) {
            return MoodLaunchResult(
                success = false,
                message = "Spotify is asleep — tap Play once or open Spotify",
                dnaSummary = plan.dnaSummary,
                trackCount = ordered.size
            )
        }

        scheduleBackgroundPreWarm(context, delayMs = 15_000L)
        return MoodLaunchResult(
            success = true,
            message = "${ordered.size} fresh tracks · ${plan.dnaSummary}$sleepNote",
            dnaSummary = plan.dnaSummary,
            trackCount = ordered.size
        )
    }

    private fun fetchRecentlyPlayedIds(token: String): Set<String> {
        val now = System.currentTimeMillis()
        val cached = cachedRecentIds
        if (cached.isNotEmpty() && now - cachedRecentAtMs < RECENTLY_PLAYED_CACHE_MS) {
            return cached
        }
        val out = HashSet<String>()
        val body = apiGet(token, "https://api.spotify.com/v1/me/player/recently-played?limit=50") ?: return cached
        try {
            val items = JSONObject(body).optJSONArray("items") ?: return cached
            for (i in 0 until items.length()) {
                val id = items.optJSONObject(i)?.optJSONObject("track")?.optString("id", "").orEmpty()
                if (id.isNotBlank()) out.add(id)
            }
        } catch (_: Throwable) {
        }
        if (out.isNotEmpty()) {
            cachedRecentIds = out
            cachedRecentAtMs = now
        }
        return out
    }

    private suspend fun fetchLikedTracksCached(context: Context, token: String): List<SpotifyTrackCandidate> {
        val cachedJson = SpotifyPrefsStore.getCachedLikedTracksJson(context)
        if (!cachedJson.isNullOrBlank()) {
            try {
                val arr = JSONArray(cachedJson)
                val restored = ArrayList<SpotifyTrackCandidate>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "")
                    val uri = o.optString("uri", "")
                    if (id.isBlank() || uri.isBlank()) continue
                    restored.add(
                        SpotifyTrackCandidate(
                            id = id,
                            uri = uri,
                            name = o.optString("n", ""),
                            primaryArtistId = o.optString("aid", ""),
                            primaryArtistName = o.optString("an", ""),
                            albumName = o.optString("al", ""),
                            popularity = o.optInt("p", 50),
                            durationMs = o.optLong("d", 0L)
                        )
                    )
                }
                if (restored.isNotEmpty()) return restored
            } catch (_: Throwable) {
            }
        }

        // Deep-fetch up to 250 Liked Songs (5 pages x 50) in parallel once every 12 hours
        val offsets = listOf(0, 50, 100, 150, 200)
        val pages = coroutineScope {
            offsets.map { off ->
                async(Dispatchers.IO) { fetchLikedTracksPage(token, off) }
            }.awaitAll()
        }
        val seen = HashSet<String>()
        val out = ArrayList<SpotifyTrackCandidate>(250)
        for (page in pages) {
            for (t in page) {
                if (seen.add(t.id)) out.add(t)
            }
        }
        if (out.isNotEmpty()) {
            try {
                val arr = JSONArray()
                for (t in out) {
                    arr.put(
                        JSONObject()
                            .put("id", t.id)
                            .put("uri", t.uri)
                            .put("n", t.name)
                            .put("aid", t.primaryArtistId)
                            .put("an", t.primaryArtistName)
                            .put("al", t.albumName)
                            .put("p", t.popularity)
                            .put("d", t.durationMs)
                    )
                }
                SpotifyPrefsStore.saveCachedLikedTracksJson(context, arr.toString())
            } catch (_: Throwable) {
            }
        }
        return out
    }

    private fun fetchLikedTracksPage(token: String, offset: Int): List<SpotifyTrackCandidate> {
        val out = ArrayList<SpotifyTrackCandidate>()
        val body = apiGet(token, "https://api.spotify.com/v1/me/tracks?limit=50&offset=$offset") ?: return out
        try {
            val items = JSONObject(body).optJSONArray("items") ?: return out
            for (i in 0 until items.length()) {
                val track = items.optJSONObject(i)?.optJSONObject("track") ?: continue
                parseTrack(track)?.let { out.add(it) }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun searchTracks(token: String, query: String, offset: Int): List<SpotifyTrackCandidate> {
        val out = ArrayList<SpotifyTrackCandidate>()
        val qEnc = try { URLEncoder.encode(query, "UTF-8") } catch (_: Exception) { return out }
        // 2026 Development Mode compliant: limit=10
        val url = "https://api.spotify.com/v1/search?q=$qEnc&type=track&market=IN&limit=10&offset=${offset.coerceIn(0, 500)}"
        val body = apiGet(token, url) ?: return out
        try {
            val items = JSONObject(body).optJSONObject("tracks")?.optJSONArray("items") ?: return out
            for (i in 0 until items.length()) {
                val t = items.optJSONObject(i) ?: continue
                parseTrack(t)?.let { out.add(it) }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    /** BeatWall v28.5 — Dec 2026 Personal Tier best_match=true track search for exact-hit relevance. */
    private fun searchTracksBestMatch(token: String, query: String, offset: Int): List<SpotifyTrackCandidate> {
        val out = ArrayList<SpotifyTrackCandidate>()
        val qEnc = try { URLEncoder.encode(query, "UTF-8") } catch (_: Exception) { return out }
        val bm = if (offset == 0) "&best_match=true" else ""
        val url = "https://api.spotify.com/v1/search?q=$qEnc&type=track&market=IN&limit=10&offset=${offset.coerceIn(0, 500)}$bm"
        val body = apiGet(token, url) ?: return out
        try {
            val items = JSONObject(body).optJSONObject("tracks")?.optJSONArray("items") ?: return out
            for (i in 0 until items.length()) {
                val t = items.optJSONObject(i) ?: continue
                parseTrack(t)?.let { out.add(it) }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    /** BeatWall v31.1 — 4-in-1 Dec 2026 Combined Search (track + album + artist + playlist + best_match=true in 1 HTTP call). */
    private fun searchCombinedBestMatch(token: String, query: String, coreTokens: Set<String>): CombinedSearchResult {
        val empty = CombinedSearchResult(null, emptyList(), null, emptyList(), emptyList())
        val clean = query.trim()
        if (clean.isBlank()) return empty
        val qEnc = try { URLEncoder.encode(clean, "UTF-8") } catch (_: Exception) { return empty }
        val url = "https://api.spotify.com/v1/search?q=$qEnc&type=track,album,artist,playlist&market=IN&limit=10&best_match=true"
        val body = apiGet(token, url) ?: return empty
        var bestTrack: SpotifyTrackCandidate? = null
        val tracks = ArrayList<SpotifyTrackCandidate>()
        var matchedArtist: Pair<String, String>? = null
        val albumIds = ArrayList<String>()
        val playlists = ArrayList<Pair<String, Int>>()
        try {
            val root = JSONObject(body)
            val bmItems = root.optJSONObject("best_match")?.optJSONArray("items")
            if (bmItems != null && bmItems.length() > 0) {
                val firstBm = bmItems.optJSONObject(0)
                if (firstBm != null && firstBm.optString("type", "").equals("track", ignoreCase = true)) {
                    bestTrack = parseTrack(firstBm)
                }
            }
            val trackItems = root.optJSONObject("tracks")?.optJSONArray("items")
            if (trackItems != null) {
                for (i in 0 until trackItems.length()) {
                    val t = trackItems.optJSONObject(i) ?: continue
                    parseTrack(t)?.let { tracks.add(it) }
                }
            }
            if (bestTrack == null) bestTrack = tracks.firstOrNull()

            val cleanLow = clean.lowercase(Locale.US)
            val artistItems = root.optJSONObject("artists")?.optJSONArray("items")
            if (artistItems != null && cleanLow.length >= 3) {
                for (i in 0 until minOf(artistItems.length(), 3)) {
                    val a = artistItems.optJSONObject(i) ?: continue
                    val id = a.optString("id", "")
                    val name = a.optString("name", "")
                    val nameLow = name.trim().lowercase(Locale.US)
                    if (id.isBlank() || nameLow.isBlank()) continue
                    if (nameLow == cleanLow || (cleanLow.length >= 5 && (nameLow.contains(cleanLow) || cleanLow.contains(nameLow)))) {
                        matchedArtist = Pair(id, name)
                        artistIdCache.put(nameLow, id)
                        break
                    }
                }
            }

            val albItems = root.optJSONObject("albums")?.optJSONArray("items")
            if (albItems != null) {
                for (i in 0 until minOf(albItems.length(), 6)) {
                    val id = albItems.optJSONObject(i)?.optString("id", "").orEmpty()
                    if (id.isNotBlank()) albumIds.add(id)
                }
            }

            val plItems = root.optJSONObject("playlists")?.optJSONArray("items")
            if (plItems != null) {
                for (i in 0 until plItems.length()) {
                    val pl = plItems.optJSONObject(i) ?: continue
                    val id = pl.optString("id", "")
                    val plName = pl.optString("name", "")
                    val plDesc = pl.optString("description", "")
                    val ownerId = pl.optJSONObject("owner")?.optString("id", "").orEmpty()
                    val total = pl.optJSONObject("items")?.optInt("total", 0)
                        ?: pl.optJSONObject("tracks")?.optInt("total", 0)
                        ?: 0
                    if (id.isBlank() || total < 4) continue
                    if (ownerId.equals("spotify", ignoreCase = true)) continue
                    if (plName.contains("beatwall", ignoreCase = true)) continue
                    val hay = "$plName $plDesc".lowercase(Locale.US)
                    if (coreTokens.isNotEmpty() && coreTokens.none { hay.contains(it) }) continue
                    playlists.add(Pair(id, total))
                }
            }
        } catch (_: Throwable) {
        }
        return CombinedSearchResult(bestTrack, tracks, matchedArtist, albumIds, playlists)
    }

    /** BeatWall v31.1 — Batch GET /v1/albums?ids=... (restored Dec 2026) with album.label caching. */
    private fun fetchAlbumsByIds(token: String, albumIds: List<String>, maxTracksPerAlbum: Int = 8): List<SpotifyTrackCandidate> {
        val out = ArrayList<SpotifyTrackCandidate>()
        val cleanIds = albumIds.filter { it.isNotBlank() }.distinct().take(10)
        if (cleanIds.isEmpty()) return out
        val batchBody = apiGet(token, "https://api.spotify.com/v1/albums?ids=${cleanIds.joinToString(",")}&market=IN")
            ?: return out
        try {
            val albums = JSONObject(batchBody).optJSONArray("albums") ?: return out
            for (i in 0 until albums.length()) {
                val alb = albums.optJSONObject(i) ?: continue
                val albName = alb.optString("name", "")
                val albLabel = alb.optString("label", "").trim().lowercase(Locale.US)
                if (albName.isNotBlank() && albLabel.isNotBlank()) {
                    albumLabelCache.put(albName.trim().lowercase(Locale.US), albLabel)
                }
                val tracks = alb.optJSONObject("tracks")?.optJSONArray("items") ?: continue
                for (j in 0 until minOf(tracks.length(), maxTracksPerAlbum)) {
                    val tr = tracks.optJSONObject(j) ?: continue
                    val id = tr.optString("id", "")
                    val uri = tr.optString("uri", "")
                    val name = tr.optString("name", "")
                    if (id.isBlank() || uri.isBlank() || name.isBlank()) continue
                    val firstArtist = tr.optJSONArray("artists")?.optJSONObject(0)
                    val aId = firstArtist?.optString("id", "").orEmpty().ifBlank { name }
                    val aName = firstArtist?.optString("name", "").orEmpty()
                    val dur = tr.optLong("duration_ms", 0L)
                    out.add(SpotifyTrackCandidate(id, uri, name, albName, aId, aName, 55, dur))
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    /** BeatWall v28.5 — Album catalog search (GET /v1/search?type=album -> batch GET /v1/albums?ids=...). */
    private fun searchAlbumsAndFetchTracks(token: String, query: String, limit: Int = 4): List<SpotifyTrackCandidate> {
        val qEnc = try { URLEncoder.encode(query, "UTF-8") } catch (_: Exception) { return emptyList() }
        val searchBody = apiGet(token, "https://api.spotify.com/v1/search?q=$qEnc&type=album&market=IN&limit=${limit.coerceIn(1, 6)}")
            ?: return emptyList()
        val albumIds = ArrayList<String>()
        try {
            val items = JSONObject(searchBody).optJSONObject("albums")?.optJSONArray("items") ?: return emptyList()
            for (i in 0 until items.length()) {
                val id = items.optJSONObject(i)?.optString("id", "").orEmpty()
                if (id.isNotBlank()) albumIds.add(id)
            }
        } catch (_: Throwable) {
            return emptyList()
        }
        return fetchAlbumsByIds(token, albumIds, maxTracksPerAlbum = 8)
    }

    /**
     * BeatWall v28.5 — Relevance-Scored Public Playlist Miner for Quick Search:
     * Preserves Spotify's top rank order, scores each playlist's title + description against coreTokens,
     * and REJECTS off-topic playlists with zero core-token match instead of blindly shuffling them in.
     */
    private suspend fun mineRelevantPlaylistsForQuery(
        token: String,
        playlistQueries: List<String>,
        coreTokens: Set<String>,
        maxPlaylists: Int = 3,
        sem: Semaphore? = null
    ): PlaylistMiningResult {
        val cleanQueries = playlistQueries.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(3)
        if (cleanQueries.isEmpty()) return PlaylistMiningResult(emptyList(), emptyMap(), emptyMap())

        data class ScoredPlaylist(val id: String, val total: Int, val score: Float)
        val discovered = coroutineScope {
            cleanQueries.mapIndexed { qIdx, q ->
                async(Dispatchers.IO) {
                    val found = ArrayList<ScoredPlaylist>()
                    val qEnc = try { URLEncoder.encode(q, "UTF-8") } catch (_: Exception) { return@async found }
                    val url = "https://api.spotify.com/v1/search?q=$qEnc&type=playlist&market=IN&limit=8"
                    val body = (if (sem != null) sem.withPermit { apiGet(token, url) } else apiGet(token, url))
                        ?: return@async found
                    try {
                        val items = JSONObject(body).optJSONObject("playlists")?.optJSONArray("items")
                            ?: return@async found
                        for (i in 0 until items.length()) {
                            val pl = items.optJSONObject(i) ?: continue
                            val id = pl.optString("id", "")
                            val plName = pl.optString("name", "")
                            val plDesc = pl.optString("description", "")
                            val ownerId = pl.optJSONObject("owner")?.optString("id", "").orEmpty()
                            val total = pl.optJSONObject("items")?.optInt("total", 0)
                                ?: pl.optJSONObject("tracks")?.optInt("total", 0)
                                ?: 0
                            if (id.isBlank() || total < 4) continue
                            if (ownerId.equals("spotify", ignoreCase = true)) continue
                            if (plName.contains("beatwall", ignoreCase = true)) continue

                            val hay = "$plName $plDesc".lowercase(Locale.US)
                            val coreHits = if (coreTokens.isEmpty()) 1 else coreTokens.count { hay.contains(it) }
                            if (coreTokens.isNotEmpty() && coreHits == 0) continue

                            val rankBonus = (8 - i).coerceAtLeast(0) * 0.25f + (if (qIdx == 0) 0.8f else 0f)
                            val score = (coreHits * 2.5f) + rankBonus
                            found.add(ScoredPlaylist(id, total, score))
                        }
                    } catch (_: Throwable) {
                    }
                    found
                }
            }.awaitAll().flatten()
        }

        val bestPlaylists = discovered
            .distinctBy { it.id }
            .sortedByDescending { it.score }
            .take(maxPlaylists)
        if (bestPlaylists.isEmpty()) return PlaylistMiningResult(emptyList(), emptyMap(), emptyMap())

        val perPlaylistSlices = coroutineScope {
            bestPlaylists.map { pl ->
                async(Dispatchers.IO) {
                    val maxOff = (pl.total - 40).coerceIn(0, 60)
                    val offset = if (maxOff > 0) Random.nextInt(minOf(maxOff, 20) + 1) else 0
                    if (sem != null) sem.withPermit { fetchPlaylistTracksSlice(token, pl.id, offset) }
                    else fetchPlaylistTracksSlice(token, pl.id, offset)
                }
            }.awaitAll()
        }

        val trackCo = HashMap<String, Int>()
        val artistCo = HashMap<String, Int>()
        val merged = ArrayList<SpotifyTrackCandidate>()
        for (slice in perPlaylistSlices) {
            val seenTracksInPl = HashSet<String>()
            val seenArtistsInPl = HashSet<String>()
            for (t in slice) {
                merged.add(t)
                if (seenTracksInPl.add(t.id)) {
                    trackCo[t.id] = (trackCo[t.id] ?: 0) + 1
                }
                if (seenArtistsInPl.add(t.primaryArtistId)) {
                    artistCo[t.primaryArtistId] = (artistCo[t.primaryArtistId] ?: 0) + 1
                }
            }
        }
        return PlaylistMiningResult(merged.distinctBy { it.id }, trackCo, artistCo)
    }

    private fun parseTrack(obj: JSONObject): SpotifyTrackCandidate? {
        val id = obj.optString("id", "")
        val uri = obj.optString("uri", "")
        val name = obj.optString("name", "")
        if (id.isBlank() || uri.isBlank() || name.isBlank()) return null
        val albumName = obj.optJSONObject("album")?.optString("name", "").orEmpty()
        val artists = obj.optJSONArray("artists")
        val firstArtist = artists?.optJSONObject(0)
        val artistId = firstArtist?.optString("id", "").orEmpty().ifBlank { name }
        val artistName = firstArtist?.optString("name", "").orEmpty()
        val pop = obj.optInt("popularity", 40)
        val dur = obj.optLong("duration_ms", 0L)
        return SpotifyTrackCandidate(id, uri, name, albumName, artistId, artistName, pop, dur)
    }

    /**
     * Mines community playlists matching playlistQueries,
     * skips owner=="spotify" and "BeatWall" playlists, and counts cross-playlist co-occurrence
     * for every track & artist to recreate collaborative filtering without /recommendations.
     */
    private suspend fun mineCommunityPlaylistsWithCoOccurrence(
        token: String,
        playlistQueries: List<String>,
        maxPlaylists: Int = 4,
        presetFilter: MoodPreset? = null,
        isMorningSacred: Boolean = false,
        sem: Semaphore? = null
    ): PlaylistMiningResult {
        val cleanQueries = playlistQueries.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(3)
        if (cleanQueries.isEmpty()) return PlaylistMiningResult(emptyList(), emptyMap(), emptyMap())

        val discovered = coroutineScope {
            cleanQueries.map { q ->
                async(Dispatchers.IO) {
                    val found = ArrayList<Pair<String, Int>>()
                    val qEnc = try { URLEncoder.encode(q, "UTF-8") } catch (_: Exception) { return@async found }
                    val url = "https://api.spotify.com/v1/search?q=$qEnc&type=playlist&market=IN&limit=8"
                    val body = (if (sem != null) sem.withPermit { apiGet(token, url) } else apiGet(token, url))
                        ?: return@async found
                    try {
                        val items = JSONObject(body).optJSONObject("playlists")?.optJSONArray("items")
                            ?: return@async found
                        for (i in 0 until items.length()) {
                            val pl = items.optJSONObject(i) ?: continue
                            val id = pl.optString("id", "")
                            val plName = pl.optString("name", "")
                            val ownerId = pl.optJSONObject("owner")?.optString("id", "").orEmpty()
                            val total = pl.optJSONObject("items")?.optInt("total", 0)
                                ?: pl.optJSONObject("tracks")?.optInt("total", 0)
                                ?: 0
                            if (id.isBlank() || total < 5) continue
                            if (ownerId.equals("spotify", ignoreCase = true)) continue
                            if (plName.contains("beatwall", ignoreCase = true)) continue
                            val activeSlotPl = appCtxRef?.let { MoodDialMatrix.detectMicroSlot(it) }
                            if (presetFilter != null && !MoodDialMatrix.isPlaylistTitleRelevantForPreset(presetFilter, plName, isMorningSacred, microSlot = activeSlotPl)) continue
                            found.add(Pair(id, total))
                        }
                    } catch (_: Throwable) {
                    }
                    found
                }
            }.awaitAll().flatten()
        }

        val uniquePlaylists = discovered
            .distinctBy { it.first }
            .shuffled()
            .take(maxPlaylists)
        if (uniquePlaylists.isEmpty()) return PlaylistMiningResult(emptyList(), emptyMap(), emptyMap())

        val perPlaylistSlices = coroutineScope {
            uniquePlaylists.map { (plId, total) ->
                async(Dispatchers.IO) {
                    val maxOff = (total - 50).coerceIn(0, 200)
                    val offset = if (maxOff > 0) Random.nextInt(0, maxOff + 1) else 0
                    if (sem != null) sem.withPermit { fetchPlaylistTracksSlice(token, plId, offset) }
                    else fetchPlaylistTracksSlice(token, plId, offset)
                }
            }.awaitAll()
        }

        val trackCounts = HashMap<String, Int>()
        val artistCounts = HashMap<String, Int>()
        val uniqueTracks = LinkedHashMap<String, SpotifyTrackCandidate>()

        for (slice in perPlaylistSlices) {
            val seenTrackInPl = HashSet<String>()
            val seenArtistInPl = HashSet<String>()
            for (t in slice) {
                if (seenTrackInPl.add(t.id)) {
                    trackCounts[t.id] = (trackCounts[t.id] ?: 0) + 1
                }
                if (t.primaryArtistId.isNotBlank() && seenArtistInPl.add(t.primaryArtistId)) {
                    artistCounts[t.primaryArtistId] = (artistCounts[t.primaryArtistId] ?: 0) + 1
                }
                if (t.id !in uniqueTracks) {
                    uniqueTracks[t.id] = t
                }
            }
        }
        return PlaylistMiningResult(uniqueTracks.values.toList(), trackCounts, artistCounts)
    }

    /** BeatWall v31.1 — 30-min cached Dec 2026 GET /playlists/{id}/items with safe fields= trimming & session fallback. */
    private fun fetchPlaylistTracksSlice(token: String, playlistId: String, offset: Int): List<SpotifyTrackCandidate> {
        val cacheKey = "$playlistId:$offset"
        val now = System.currentTimeMillis()
        playlistSliceCache.get(cacheKey)?.let { cached ->
            if (now - cached.cachedAtMs < MEDIA_SLICE_TTL_MS && cached.tracks.isNotEmpty()) {
                return cached.tracks
            }
        }
        fun parseSlice(rawBody: String?): List<SpotifyTrackCandidate> {
            val list = ArrayList<SpotifyTrackCandidate>()
            if (rawBody.isNullOrBlank()) return list
            try {
                val items = JSONObject(rawBody).optJSONArray("items") ?: return list
                for (i in 0 until items.length()) {
                    val entry = items.optJSONObject(i) ?: continue
                    val track = entry.optJSONObject("item") ?: entry.optJSONObject("track") ?: continue
                    if (track.optBoolean("is_local", false)) continue
                    parseTrack(track)?.let { list.add(it) }
                }
            } catch (_: Throwable) {
            }
            return list
        }
        val fieldsParam = "items(item(id,uri,name,duration_ms,popularity,is_local,album(name),artists(id,name)),track(id,uri,name,duration_ms,popularity,is_local,album(name),artists(id,name)))"
        val fieldsEnc = try { URLEncoder.encode(fieldsParam, "UTF-8") } catch (_: Exception) { "" }
        var out: List<SpotifyTrackCandidate> = emptyList()
        if (playlistFieldsSupported && fieldsEnc.isNotBlank()) {
            val trimmedBody = apiGet(
                token,
                "https://api.spotify.com/v1/playlists/$playlistId/items?market=IN&limit=50&offset=$offset&fields=$fieldsEnc"
            )
            out = parseSlice(trimmedBody)
            // Only retry unfiltered if HTTP 200 returned JSON with "items" yet parsed empty (never on 404/429/timeout null)
            if (out.isEmpty() && !trimmedBody.isNullOrBlank() && trimmedBody.contains("\"items\"")) {
                val fullBody = apiGet(
                    token,
                    "https://api.spotify.com/v1/playlists/$playlistId/items?market=IN&limit=50&offset=$offset"
                )
                val fullOut = parseSlice(fullBody)
                if (fullOut.isNotEmpty()) {
                    playlistFieldsSupported = false
                    out = fullOut
                }
            }
        } else {
            val fullBody = apiGet(
                token,
                "https://api.spotify.com/v1/playlists/$playlistId/items?market=IN&limit=50&offset=$offset"
            ) ?: apiGet(
                token,
                "https://api.spotify.com/v1/playlists/$playlistId/tracks?market=IN&limit=50&offset=$offset"
            )
            out = parseSlice(fullBody)
        }
        if (out.isNotEmpty()) {
            playlistSliceCache.put(cacheKey, TimedTracks(out, now))
        }
        return out
    }

    /**
     * BeatWall v28.1 — Dec 2026 Personal Tier Artist Discography Miner:
     * Replaces deprecated /artists/{id}/top-tracks with GET /artists/{id}/albums + restored batch GET /albums?ids=...
     * to unlock real studio albums & singles of regional, devotional, and Indian artists.
     */
    private fun fetchArtistDiscographyTracksByName(token: String, artistName: String): List<SpotifyTrackCandidate> {
        val cleanName = artistName.trim()
        if (cleanName.isBlank()) return emptyList()
        val cacheKey = cleanName.lowercase(Locale.US)
        val nowMs = System.currentTimeMillis()
        discogCache.get(cacheKey)?.let { cached ->
            if (nowMs - cached.cachedAtMs < MEDIA_SLICE_TTL_MS && cached.tracks.isNotEmpty()) {
                return cached.tracks
            }
        }
        var artistId = artistIdCache.get(cacheKey)
        if (artistId.isNullOrBlank()) {
            val qEnc = try { URLEncoder.encode(cleanName, "UTF-8") } catch (_: Exception) { return emptyList() }
            val searchBody = apiGet(
                token,
                "https://api.spotify.com/v1/search?q=$qEnc&type=artist&market=IN&limit=3"
            ) ?: return emptyList()
            try {
                val items = JSONObject(searchBody).optJSONObject("artists")?.optJSONArray("items")
                if (items != null && items.length() > 0) {
                    var bestId = items.optJSONObject(0)?.optString("id", "").orEmpty()
                    for (i in 0 until items.length()) {
                        val a = items.optJSONObject(i) ?: continue
                        if (a.optString("name", "").equals(cleanName, ignoreCase = true)) {
                            bestId = a.optString("id", "")
                            break
                        }
                    }
                    if (bestId.isNotBlank()) {
                        artistId = bestId
                        artistIdCache.put(cacheKey, bestId)
                    }
                }
            } catch (_: Throwable) {
            }
        }
        if (artistId.isNullOrBlank()) return emptyList()

        val albumsBody = apiGet(
            token,
            "https://api.spotify.com/v1/artists/$artistId/albums?include_groups=album,single&market=IN&limit=10"
        ) ?: return emptyList()
        val albumIds = ArrayList<String>()
        try {
            val items = JSONObject(albumsBody).optJSONArray("items") ?: return emptyList()
            for (i in 0 until items.length()) {
                val id = items.optJSONObject(i)?.optString("id", "").orEmpty()
                if (id.isNotBlank()) albumIds.add(id)
            }
        } catch (_: Throwable) {
        }
        val pickedIds = albumIds.distinct().shuffled().take(4)
        if (pickedIds.isEmpty()) return emptyList()

        val batchBody = apiGet(
            token,
            "https://api.spotify.com/v1/albums?ids=${pickedIds.joinToString(",")}&market=IN"
        ) ?: return emptyList()
        val out = ArrayList<SpotifyTrackCandidate>()
        try {
            val albums = JSONObject(batchBody).optJSONArray("albums") ?: return emptyList()
            for (i in 0 until albums.length()) {
                val alb = albums.optJSONObject(i) ?: continue
                val albName = alb.optString("name", "")
                val albLabel = alb.optString("label", "").trim().lowercase(Locale.US)
                if (albName.isNotBlank() && albLabel.isNotBlank()) {
                    albumLabelCache.put(albName.trim().lowercase(Locale.US), albLabel)
                }
                val albPop = alb.optInt("popularity", 50).coerceIn(30, 85)
                val tracks = alb.optJSONObject("tracks")?.optJSONArray("items") ?: continue
                for (j in 0 until tracks.length()) {
                    val tr = tracks.optJSONObject(j) ?: continue
                    val id = tr.optString("id", "")
                    val uri = tr.optString("uri", "")
                    val name = tr.optString("name", "")
                    if (id.isBlank() || uri.isBlank() || name.isBlank()) continue
                    val firstArtist = tr.optJSONArray("artists")?.optJSONObject(0)
                    val aId = firstArtist?.optString("id", "").orEmpty().ifBlank { artistId }
                    val aName = firstArtist?.optString("name", "").orEmpty().ifBlank { cleanName }
                    val dur = tr.optLong("duration_ms", 0L)
                    out.add(SpotifyTrackCandidate(id, uri, name, albName, aId, aName, albPop, dur))
                }
            }
        } catch (_: Throwable) {
        }
        if (out.isNotEmpty()) {
            discogCache.put(cacheKey, TimedTracks(out, nowMs))
        }
        return out
    }

    /** BeatWall v28.1 — Batch-fetches real Spotify artist genres[] (up to 50/call, restored Dec 2026) into artistGenresCache. */
    private suspend fun fetchArtistGenresBatch(token: String, artistIds: List<String>) {
        if (personalTierGenresStripped) return
        val missing = artistIds
            .filter { it.length in 18..26 && it.all { ch -> ch.isLetterOrDigit() } && artistGenresCache.get(it) == null }
            .distinct()
        if (missing.isEmpty()) return

        coroutineScope {
            missing.chunked(50).map { chunk ->
                async(Dispatchers.IO) {
                    val body = apiGet(token, "https://api.spotify.com/v1/artists?ids=${chunk.joinToString(",")}")
                        ?: return@async
                    try {
                        val artists = JSONObject(body).optJSONArray("artists") ?: return@async
                        var totalGenresReturned = 0
                        for (i in 0 until artists.length()) {
                            val a = artists.optJSONObject(i) ?: continue
                            val id = a.optString("id", "")
                            if (id.isBlank()) continue
                            val gArr = a.optJSONArray("genres")
                            val gSet = HashSet<String>()
                            if (gArr != null) {
                                for (j in 0 until gArr.length()) {
                                    val g = gArr.optString(j, "").trim().lowercase(Locale.US)
                                    if (g.isNotBlank()) gSet.add(g)
                                }
                            }
                            totalGenresReturned += gSet.size
                            artistGenresCache.put(id, gSet)
                        }
                        if (totalGenresReturned > 0) {
                            consecutiveEmptyGenreBatches.set(0)
                        } else if (artists.length() >= 15 || (artists.length() >= 8 && consecutiveEmptyGenreBatches.incrementAndGet() >= 2)) {
                            personalTierGenresStripped = true
                        }
                    } catch (_: Throwable) {
                    }
                }
            }.awaitAll()
        }
    }

    /**
     * BeatWall v28.1 — 12h Cached Full Personal Taste Graph:
     * Fetches Followed Artists, Short+Medium Top Artists, Top Tracks, Saved Albums, and tracks from User's own playlists in parallel.
     */
    private suspend fun fetchUserTasteProfileCached(token: String): UserTasteProfile {
        val now = System.currentTimeMillis()
        val cached = cachedTasteProfile
        if (cached != null && now - cachedTasteAtMs < TASTE_CACHE_MS) {
            return cached
        }
        if (isQuotaExceededCooldown() || !isFetchingTaste.compareAndSet(false, true)) {
            return cached ?: UserTasteProfile(emptySet(), emptyList())
        }

        val affinityArtists = HashSet<String>()
        val personalTracks = ArrayList<SpotifyTrackCandidate>()

        try {
        coroutineScope {
            val followedDef = async(Dispatchers.IO) {
                val out = HashSet<String>()
                val body = apiGet(token, "https://api.spotify.com/v1/me/following?type=artist&limit=50") ?: return@async out
                try {
                    val items = JSONObject(body).optJSONObject("artists")?.optJSONArray("items") ?: return@async out
                    for (i in 0 until items.length()) {
                        val n = items.optJSONObject(i)?.optString("name", "").orEmpty().trim().lowercase(Locale.US)
                        if (n.isNotBlank()) out.add(n)
                    }
                } catch (_: Throwable) {}
                out
            }
            val topArtistsMedDef = async(Dispatchers.IO) {
                val out = HashSet<String>()
                val body = apiGet(token, "https://api.spotify.com/v1/me/top/artists?limit=25&time_range=medium_term") ?: return@async out
                try {
                    val items = JSONObject(body).optJSONArray("items") ?: return@async out
                    for (i in 0 until items.length()) {
                        val n = items.optJSONObject(i)?.optString("name", "").orEmpty().trim().lowercase(Locale.US)
                        if (n.isNotBlank()) out.add(n)
                    }
                } catch (_: Throwable) {}
                out
            }
            val topArtistsShortDef = async(Dispatchers.IO) {
                val out = HashSet<String>()
                val body = apiGet(token, "https://api.spotify.com/v1/me/top/artists?limit=20&time_range=short_term") ?: return@async out
                try {
                    val items = JSONObject(body).optJSONArray("items") ?: return@async out
                    for (i in 0 until items.length()) {
                        val n = items.optJSONObject(i)?.optString("name", "").orEmpty().trim().lowercase(Locale.US)
                        if (n.isNotBlank()) out.add(n)
                    }
                } catch (_: Throwable) {}
                out
            }
            val topTracksDef = async(Dispatchers.IO) {
                val out = ArrayList<SpotifyTrackCandidate>()
                val body = apiGet(token, "https://api.spotify.com/v1/me/top/tracks?limit=25&time_range=medium_term") ?: return@async out
                try {
                    val items = JSONObject(body).optJSONArray("items") ?: return@async out
                    for (i in 0 until items.length()) {
                        val t = items.optJSONObject(i) ?: continue
                        parseTrack(t)?.let { out.add(it) }
                    }
                } catch (_: Throwable) {}
                out
            }
            val savedAlbumsDef = async(Dispatchers.IO) {
                val out = ArrayList<SpotifyTrackCandidate>()
                val body = apiGet(token, "https://api.spotify.com/v1/me/albums?limit=15&market=IN") ?: return@async out
                try {
                    val items = JSONObject(body).optJSONArray("items") ?: return@async out
                    for (i in 0 until items.length()) {
                        val alb = items.optJSONObject(i)?.optJSONObject("album") ?: continue
                        val albName = alb.optString("name", "")
                        val albPop = alb.optInt("popularity", 55)
                        val tracks = alb.optJSONObject("tracks")?.optJSONArray("items") ?: continue
                        for (j in 0 until minOf(tracks.length(), 6)) {
                            val tr = tracks.optJSONObject(j) ?: continue
                            val id = tr.optString("id", "")
                            val uri = tr.optString("uri", "")
                            val name = tr.optString("name", "")
                            if (id.isBlank() || uri.isBlank() || name.isBlank()) continue
                            val firstArtist = tr.optJSONArray("artists")?.optJSONObject(0)
                            val aId = firstArtist?.optString("id", "").orEmpty().ifBlank { name }
                            val aName = firstArtist?.optString("name", "").orEmpty()
                            out.add(SpotifyTrackCandidate(id, uri, name, albName, aId, aName, albPop, tr.optLong("duration_ms", 0L)))
                        }
                    }
                } catch (_: Throwable) {}
                out
            }
            val userPlaylistsDef = async(Dispatchers.IO) {
                val out = ArrayList<SpotifyTrackCandidate>()
                val body = apiGet(token, "https://api.spotify.com/v1/me/playlists?limit=15") ?: return@async out
                val plIds = ArrayList<String>()
                try {
                    val items = JSONObject(body).optJSONArray("items") ?: return@async out
                    for (i in 0 until items.length()) {
                        val pl = items.optJSONObject(i) ?: continue
                        val id = pl.optString("id", "")
                        val plName = pl.optString("name", "")
                        val ownerId = pl.optJSONObject("owner")?.optString("id", "").orEmpty()
                        if (id.isBlank() || plName.contains("beatwall", ignoreCase = true)) continue
                        if (ownerId.equals("spotify", ignoreCase = true)) continue
                        plIds.add(id)
                    }
                } catch (_: Throwable) {}
                for (plId in plIds.shuffled().take(2)) {
                    out.addAll(fetchPlaylistTracksSlice(token, plId, 0))
                }
                out
            }

            affinityArtists.addAll(followedDef.await())
            affinityArtists.addAll(topArtistsMedDef.await())
            affinityArtists.addAll(topArtistsShortDef.await())
            personalTracks.addAll(topTracksDef.await())
            personalTracks.addAll(savedAlbumsDef.await())
            personalTracks.addAll(userPlaylistsDef.await())
        }

        val profile = UserTasteProfile(affinityArtists, personalTracks.distinctBy { it.id })
        if (affinityArtists.isNotEmpty() || personalTracks.isNotEmpty()) {
            cachedTasteProfile = profile
            cachedTasteAtMs = now
        }
        return profile
        } finally {
            isFetchingTaste.set(false)
        }
    }

    private fun ensureMoodDialPlaylist(context: Context, token: String, dnaSummary: String): Pair<String?, String> {
        val savedId = SpotifyPrefsStore.getPlaylistId(context)
        if (savedId.isNotBlank()) {
            // BeatWall v31.7.4 — Skip redundant PUT /playlists/{id} when description is unchanged (saves Spotify quota).
            val newDesc = "BeatWall 9-Axis MoodDial · $dnaSummary"
            if (newDesc != lastUpdatedPlaylistDesc) {
                appIoScope.launch {
                    try {
                        val descBody = JSONObject()
                            .put("description", newDesc)
                            .toString()
                        val (putCode, _) = apiSend(token, "PUT", "https://api.spotify.com/v1/playlists/$savedId", descBody)
                        if (putCode in 200..299) {
                            lastUpdatedPlaylistDesc = newDesc
                        }
                    } catch (_: Throwable) {}
                }
            }
            return Pair(savedId, "OK")
        }

        // Check existing user playlists for "BeatWall MoodDial"
        val existingBody = apiGet(token, "https://api.spotify.com/v1/me/playlists?limit=30")
        if (!existingBody.isNullOrBlank()) {
            try {
                val items = JSONObject(existingBody).optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val pl = items.optJSONObject(i) ?: continue
                        if (pl.optString("name", "").equals(PLAYLIST_NAME, ignoreCase = true)) {
                            val foundId = pl.optString("id", "")
                            if (foundId.isNotBlank()) {
                                SpotifyPrefsStore.setPlaylistId(context, foundId)
                                return Pair(foundId, "OK")
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        // Feb 2026 Spotify Web API: POST /v1/me/playlists (replaces removed /v1/users/{id}/playlists)
        val createPayload = JSONObject()
            .put("name", PLAYLIST_NAME)
            .put("public", false)
            .put("description", "BeatWall 9-Axis MoodDial · $dnaSummary")
            .toString()
        val (code, resp) = apiSend(token, "POST", "https://api.spotify.com/v1/me/playlists", createPayload)
        if (code in 200..299 && !resp.isNullOrBlank()) {
            val newId = JSONObject(resp).optString("id", "")
            if (newId.isNotBlank()) {
                SpotifyPrefsStore.setPlaylistId(context, newId)
                return Pair(newId, "OK")
            }
        }
        return Pair(null, "HTTP $code")
    }


    /** BeatWall v26.5 — One-Tap Dislike & Ban (60-day blocklist + strip artist from mood DNA + instant skip). */
    suspend fun dislikeCurrentTrack(context: Context): MoodLaunchResult = withContext(Dispatchers.IO) {
        val tracker = MediaSessionTracker.getInstance(context)
        val cur = tracker.getCurrentState()
        val title = cur?.title?.trim().orEmpty().ifBlank { SpotifyPrefsStore.getNowPlayingWidgetTitle(context).orEmpty() }
        val artist = cur?.artist?.trim().orEmpty().ifBlank { SpotifyPrefsStore.getNowPlayingWidgetArtist(context) }
        if (title.isBlank()) {
            return@withContext MoodLaunchResult(false, "Play a track first to dislike & skip")
        }
        SpotifyPrefsStore.banTrack(context, title, artist)
        if (artist.isNotBlank()) {
            SpotifyPrefsStore.recordQuickSkipArtist(context, artist)
            val activeMood = SpotifyPrefsStore.getActiveMoodId(context)
            SpotifyPrefsStore.removeArtistFromMood(context, activeMood, artist)
        }
        tracker.skipToNext()
        MoodLaunchResult(true, "👎 Skipped & muted · ${title.take(24)}")
    }

    /** BeatWall v27.2 — Jump directly to a track in the active BeatWall MoodDial queue (with cold-start Spotify wake!). */
    suspend fun playQueueTrackAt(context: Context, index: Int): Boolean = withContext(Dispatchers.IO) {
        val (_, items) = getActiveQueueSnapshot(context)
        if (index !in items.indices) return@withContext false
        val token = SpotifyAuthManager.getValidAccessToken(context) ?: return@withContext false
        val playlistId = SpotifyPrefsStore.getPlaylistId(context)
        if (activeQueueBackedByPlaylist && playlistId.isNotBlank()) {
            return@withContext wakeAndPlaySpotifyContext(
                context = context,
                token = token,
                contextUri = "spotify:playlist:$playlistId",
                playlistId = playlistId,
                offsetIndex = index
            )
        }
        val targetUri = items[index].uri
        var phoneId = findSmartphoneDeviceId(token)
        if (phoneId.isNullOrBlank()) {
            if (wakeSpotifyViaMediaBrowser(context, targetUri, null)) {
                delay(900L)
                phoneId = findSmartphoneDeviceId(token)
            }
        }
        if (phoneId.isNullOrBlank()) return@withContext false
        val encId = try { URLEncoder.encode(phoneId, "UTF-8") } catch (_: Exception) { phoneId }
        val payload = JSONObject().put("uris", JSONArray().put(targetUri)).toString()
        val (code, _) = apiSend(token, "PUT", "https://api.spotify.com/v1/me/player/play?device_id=$encId", payload)
        code in 200..299
    }

    /**
     * BeatWall v30.0 — Live "Read the Room" Double-Skip Pivot:
     * If the user short-skips (2.5–15s) two tracks within 90 seconds on Spotify, silently calls
     * ReccoBeats (negativeSeeds = those 2 skipped IDs) + Groq curator and appends fresh pivoted
     * tracks to the active BeatWall MoodDial playlist without interrupting playback.
     */
    fun onShortSkipCheckPivot(context: Context, skippedTitle: String, skippedArtist: String, packageName: String) {
        if (packageName != PKG_SPOTIFY || skippedTitle.isBlank()) return
        val now = System.currentTimeMillis()
        val (_, qSnap) = getActiveQueueSnapshot(context)
        val lowSkip = skippedTitle.trim().lowercase(Locale.US)
        val skippedUri = qSnap.firstOrNull { it.title.trim().lowercase(Locale.US) == lowSkip }?.uri.orEmpty()
        val skippedId = skippedUri.substringAfterLast(":").trim()

        val triggerIds: List<String> = synchronized(recentShortSkipTimesAndIds) {
            while (recentShortSkipTimesAndIds.isNotEmpty() && now - recentShortSkipTimesAndIds.first().first > 90_000L) {
                recentShortSkipTimesAndIds.removeFirst()
            }
            recentShortSkipTimesAndIds.addLast(now to skippedId)
            if (recentShortSkipTimesAndIds.size >= 2 && (now - lastSkipPivotMs) > 4L * 60L * 1000L) {
                val ids = recentShortSkipTimesAndIds.map { it.second }.filter { it.isNotBlank() }.distinct()
                recentShortSkipTimesAndIds.clear()
                ids
            } else {
                emptyList()
            }
        }
        if (triggerIds.isEmpty()) return
        if (!isPivoting.compareAndSet(false, true)) return
        lastSkipPivotMs = now

        val appCtx = context.applicationContext
        appIoScope.launch {
            try {
                val token = SpotifyAuthManager.getValidAccessToken(appCtx) ?: return@launch
                val plId = SpotifyPrefsStore.getPlaylistId(appCtx)
                if (plId.isBlank() || !activeQueueBackedByPlaylist) return@launch

                // Positive seeds: pick 2 non-skipped tracks from active queue or active mood cache
                val posSeeds = qSnap.map { it.uri.substringAfterLast(":") }
                    .filter { it.isNotBlank() && it !in triggerIds }
                    .shuffled()
                    .take(2)
                if (posSeeds.isEmpty()) return@launch

                val recs = ReccoBeatsClient.fetchRecommendationCandidates(
                    seeds = posSeeds,
                    negativeSeeds = triggerIds,
                    size = 14,
                    timeoutMs = 1_100
                )
                if (recs.size < 4) return@launch

                val muted = SpotifyPrefsStore.getMutedArtists(appCtx)
                val cleanRecs = recs.filter { t ->
                    t.id !in triggerIds &&
                        t.primaryArtistName.trim().lowercase(Locale.US) !in muted &&
                        MoodDialMatrix.isCleanArtist(t.primaryArtistName) &&
                        MoodDialMatrix.isCleanTrack(t.name, t.durationMs, allowLongPieces = false) &&
                        MoodDialMatrix.isGloballyCleanTrack(t.name, t.primaryArtistName, t.albumName) &&
                        (!MoodDialMatrix.detectMicroSlot(appCtx).isSacredLocked || MoodDialMatrix.isMorningSacredVerified(t.name, t.primaryArtistName, t.albumName))
                }
                if (cleanRecs.size < 3) return@launch

                val phys = ReccoBeatsClient.fetchAudioFeaturesBatch(cleanRecs.map { it.id }, timeoutMs = 800)
                val bp = DjSearchBlueprint(
                    rawQuery = "Pivot away from $skippedArtist, fresher vibe",
                    cleanQuery = "fresher vibe",
                    intent = "CONTEXT_MOOD",
                    spotifyOperatorQueries = emptyList(),
                    spotifyBroadQueries = emptyList(),
                    ytMusicQuery = "",
                    allowRemixesMashups = false,
                    excludeTerms = listOf(skippedArtist.lowercase(Locale.US)),
                    djBadge = "DJ · Pivoted Vibe",
                    needsGroqPass2 = true
                )
                val curated = AiDjBrain.curateTracklistWithGroq(appCtx, bp, cleanRecs, phys)
                val finalPivot = separateAdjacentArtists(curated).take(10)
                if (finalPivot.isEmpty()) return@launch

                val (appended, _) = appendPlaylistItems(token, plId, finalPivot.map { it.uri })
                if (appended) {
                    // BeatWall v31.0: Real-Play History — appended pivot tracks recorded only when actually played.
                    SpotifyPrefsStore.setLastDnaLabel(appCtx, "DJ · Pivoted Vibe")
                    val mergedQ = (qSnap + finalPivot.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) })
                        .distinctBy { it.uri }
                        .takeLast(40)
                    publishActiveQueue(appCtx, "DJ · Pivoted Vibe", mergedQ)
                    MoodDialWidgetProvider.refreshAllWidgets(appCtx)
                }
            } catch (_: Throwable) {
            } finally {
                isPivoting.set(false)
            }
        }
    }

    /**
     * BeatWall v30.2 — True Resume for Android Auto Play button & post-Voice-Search recovery:
     * Sends a 1-shot PUT /v1/me/player/play with NO context_uri (resumes exact paused track at
     * exact millisecond via cached S23 Ultra device ID), falling back to targeted MEDIA_PLAY.
     */
    suspend fun resumePausedSpotifyPlayback(context: Context): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (SpotifyPrefsStore.isConnected(appCtx)) {
            val token = SpotifyAuthManager.getValidAccessToken(appCtx)
            if (!token.isNullOrBlank()) {
                var phoneId = lastKnownPhoneDeviceId ?: findSmartphoneDeviceId(token)?.also { lastKnownPhoneDeviceId = it }
                if (!phoneId.isNullOrBlank()) {
                    val encId = try { URLEncoder.encode(phoneId, "UTF-8") } catch (_: Exception) { phoneId }
                    val (code, _) = apiSend(token, "PUT", "https://api.spotify.com/v1/me/player/play?device_id=$encId", "")
                    if (code in 200..299) {
                        if (waitForLocalSpotifyPlaying(appCtx, 1_500L)) return@withContext true
                        // v31.9.1: Phantom 204 — clear cached ID and fall through to local media play button
                        lastKnownPhoneDeviceId = null
                    } else if (code == 404) {
                        lastKnownPhoneDeviceId = null
                        phoneId = findSmartphoneDeviceId(token)?.also { lastKnownPhoneDeviceId = it }
                        if (!phoneId.isNullOrBlank()) {
                            val enc2 = try { URLEncoder.encode(phoneId, "UTF-8") } catch (_: Exception) { phoneId }
                            val (code2, _) = apiSend(token, "PUT", "https://api.spotify.com/v1/me/player/play?device_id=$enc2", "")
                            if (code2 in 200..299 && waitForLocalSpotifyPlaying(appCtx, 1_500L)) return@withContext true
                        }
                    }
                }
            }
        }
        val sent = sendTargetedMediaPlayButton(appCtx, PKG_SPOTIFY)
        if (!sent) return@withContext false
        waitForLocalSpotifyPlaying(appCtx, 1_500L)
    }

    /**
     * BeatWall v30.2 — 1-Tap Manual "Pivot Vibe" for Android Auto AI DJ tab & overflow menu:
     * Uses the currently playing track as negativeSeed in ReccoBeats + Groq Pass 2 to shift the
     * queue immediately to a fresher, related vibe.
     */
    suspend fun triggerManualPivotVibe(context: Context): MoodLaunchResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        appCtxRef = appCtx
        val myGen = launchGeneration.incrementAndGet()
        activeRolls.incrementAndGet()
        lastRollStartedAtMs = System.currentTimeMillis()
        try {
        val nowTitle = SpotifyPrefsStore.getNowPlayingWidgetTitle(appCtx).orEmpty()
        val nowArtist = SpotifyPrefsStore.getNowPlayingWidgetArtist(appCtx)
        val token = SpotifyAuthManager.getValidAccessToken(appCtx)
            ?: return@withContext MoodLaunchResult(false, "Connect Spotify first")
        val (_, qSnap) = getActiveQueueSnapshot(appCtx)
        val lowNow = nowTitle.trim().lowercase(Locale.US)
        val curId = qSnap.firstOrNull { it.title.trim().lowercase(Locale.US) == lowNow }
            ?.uri?.substringAfterLast(":")?.trim().orEmpty()
        val negSeeds = if (curId.isNotBlank()) listOf(curId) else emptyList()
        val posSeeds = qSnap.map { it.uri.substringAfterLast(":") }
            .filter { it.isNotBlank() && it !in negSeeds }
            .shuffled().take(2)
        if (posSeeds.isEmpty()) {
            return@withContext triggerCustomSearch(appCtx, "fresh upbeat mix without $nowArtist".trim(), SearchModeFilter.AUTO)
        }
        val recs = ReccoBeatsClient.fetchRecommendationCandidates(
            seeds = posSeeds,
            negativeSeeds = negSeeds,
            size = 18,
            timeoutMs = 1_100
        )
        val clean = recs.filter { t ->
            t.id !in negSeeds &&
                MoodDialMatrix.isCleanArtist(t.primaryArtistName) &&
                MoodDialMatrix.isCleanTrack(t.name, t.durationMs, allowLongPieces = false) &&
                MoodDialMatrix.isGloballyCleanTrack(t.name, t.primaryArtistName, t.albumName) &&
                (!MoodDialMatrix.detectMicroSlot(appCtx).isSacredLocked || MoodDialMatrix.isMorningSacredVerified(t.name, t.primaryArtistName, t.albumName))
        }
        if (clean.size < 4) {
            return@withContext triggerCustomSearch(appCtx, "fresh mix without $nowArtist".trim(), SearchModeFilter.AUTO)
        }
        val phys = ReccoBeatsClient.fetchAudioFeaturesBatch(clean.map { it.id }, timeoutMs = 800)
        val bp = DjSearchBlueprint(
            rawQuery = "Pivot away from $nowArtist to a fresher vibe",
            cleanQuery = "fresher vibe",
            intent = "CONTEXT_MOOD",
            spotifyOperatorQueries = emptyList(),
            spotifyBroadQueries = emptyList(),
            ytMusicQuery = "",
            allowRemixesMashups = false,
            excludeTerms = listOf(nowArtist.lowercase(Locale.US)).filter { it.isNotBlank() },
            djBadge = "DJ · Pivoted Vibe",
            needsGroqPass2 = true
        )
        val curated = AiDjBrain.curateTracklistWithGroq(appCtx, bp, clean, phys)
        val finalTracks = separateAdjacentArtists(ReccoBeatsClient.sequenceDjArc(curated, phys, DjArcMode.CRUISE, false)).take(18)
        if (launchGeneration.get() != myGen) {
            return@withContext MoodLaunchResult(false, "Superseded by newer tap")
        }
        val (plId, plErr) = ensureMoodDialPlaylist(appCtx, token, "DJ · Pivoted Vibe")
        if (plId.isNullOrBlank()) return@withContext MoodLaunchResult(false, "Playlist error ($plErr)")
        val (ok, repErr) = replacePlaylistItems(token, plId, finalTracks.map { it.uri })
        if (!ok) return@withContext MoodLaunchResult(false, "Could not pivot ($repErr)")
        finalTracks.firstOrNull()?.let { SpotifyPrefsStore.recordOpenerId(appCtx, it.id, it.name) }
        SpotifyPrefsStore.setLastDnaLabel(appCtx, "DJ · Pivoted Vibe")
        publishActiveQueue(appCtx, "DJ · Pivoted Vibe", finalTracks.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) })
        wakeAndPlaySpotifyContext(appCtx, token, "spotify:playlist:$plId", plId)
        MoodLaunchResult(true, "Pivoted Vibe · ${finalTracks.size} fresh tracks", "DJ · Pivoted Vibe", finalTracks.size)
        } finally {
            activeRolls.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
    }

    /** BeatWall v26.5 — Endless Highway Auto-Refill: silently appends 12 fresh purity-gated tracks near queue end. */
    fun onTrackChangedCheckAutoRefill(context: Context, title: String, artist: String, packageName: String) {
        if (packageName != PKG_SPOTIFY || title.isBlank()) return
        if (SleepFadeController.getRemainingMinutes(context) > 0) return
        val now = System.currentTimeMillis()
        if (now - lastAutoRefillMs < AUTO_REFILL_COOLDOWN_MS) return
        val (_, currentQueue) = getActiveQueueSnapshot(context)
        if (!activeQueueBackedByPlaylist || currentQueue.size < 6) return
        val lowTitle = title.trim().lowercase(Locale.US)
        val matchIdx = currentQueue.indexOfLast { it.title.trim().lowercase(Locale.US) == lowTitle }
        val localNearEnd = matchIdx >= 0 && matchIdx >= currentQueue.size - 5
        val recentBeatWallSession = (now - lastQueuePublishedAtMs) < 2L * 60L * 60L * 1000L
        val shouldVerifyLiveQueue = !localNearEnd && matchIdx < 0 && recentBeatWallSession
        if (!localNearEnd && !shouldVerifyLiveQueue) return
        if (!isAutoRefilling.compareAndSet(false, true)) return

        val appCtx = context.applicationContext
        appIoScope.launch {
            try {
                val activeMoodId = SpotifyPrefsStore.getActiveMoodId(appCtx)
                val preset = MoodPreset.fromId(activeMoodId)
                val customQ = activeCustomRefillQuery
                val token = SpotifyAuthManager.getValidAccessToken(appCtx) ?: return@launch
                if (!localNearEnd) {
                    // BeatWall v28.3 — Verify Spotify is ACTUALLY playing BeatWall's queue (URI overlap check)
                    val expectedUris = currentQueue.map { it.uri }.toHashSet()
                    val liveRemaining = fetchLiveQueueRemainingCount(token, expectedUris)
                    if (liveRemaining == null || liveRemaining > 5) return@launch
                }
                val playlistId = SpotifyPrefsStore.getPlaylistId(appCtx)
                if (playlistId.isBlank()) return@launch

                val plan = MoodDialMatrix.buildRollPlan(appCtx, preset)
                val existingUris = currentQueue.map { it.uri }.toHashSet()
                val servedVault = SpotifyPrefsStore.getServedTrackIds(appCtx)
                val mutedArtists = SpotifyPrefsStore.getMutedArtists(appCtx)
                val cooldownArtists = SpotifyPrefsStore.getCooledDownArtists(appCtx)
                val maxPerArtist = if (preset in setOf(MoodPreset.SAMBALPURI, MoodPreset.ODIA, MoodPreset.SOUTH_FOLK, MoodPreset.SACRED, MoodPreset.SHAKTI_TANDAV, MoodPreset.VEDIC_MANTRAS)) 3 else 2

                val existingRoots = currentQueue
                    .map { MoodDialMatrix.normalizeTitleRoot(it.title) }
                    .filter { it.isNotBlank() }
                    .toHashSet()
                val seeds = plan.queries.shuffled().take(3)
                var verifiedRefillIds: Set<String> = emptySet()
                val raw: List<SpotifyTrackCandidate> = coroutineScope {
                    if (!customQ.isNullOrBlank()) {
                        val cPlan = MoodDialMatrix.buildCustomSearchPlan(customQ)
                        val plDef = async(Dispatchers.IO) {
                            mineCommunityPlaylistsWithCoOccurrence(token, cPlan.playlistQueries.take(1), maxPlaylists = 1).tracks
                        }
                        val sDefs = cPlan.trackQueries.shuffled().take(3).map { q ->
                            async(Dispatchers.IO) { searchTracks(token, q, Random.nextInt(0, 10)) }
                        }
                        val plTracks = plDef.await()
                        verifiedRefillIds = plTracks.map { it.id }.toHashSet()
                        plTracks + sDefs.awaitAll().flatten()
                    } else {
                        val plDef = async(Dispatchers.IO) {
                            mineCommunityPlaylistsWithCoOccurrence(token, plan.playlistQueries.take(1), maxPlaylists = 1, presetFilter = preset, isMorningSacred = (plan.window == CircadianWindow.DAWN_WAKEUP || plan.window == CircadianWindow.MORNING_FOCUS)).tracks
                        }
                        val searchDefs = seeds.map { spec ->
                            async(Dispatchers.IO) {
                                searchTracks(token, spec.query, spec.offset)
                            }
                        }
                        val plTracks = plDef.await()
                        verifiedRefillIds = plTracks.map { it.id }.toHashSet()
                        plTracks + searchDefs.awaitAll().flatten()
                    }
                }
                withTimeoutOrNull(1_800L) {
                    fetchArtistGenresBatch(token, raw.map { it.primaryArtistId }.distinct().take(50))
                }
                val added = ArrayList<SpotifyTrackCandidate>()
                val usedArtists = HashMap<String, Int>()
                val usedAlbums = HashMap<String, Int>()
                for (t in raw.shuffled()) {
                    if (added.size >= AUTO_REFILL_COUNT) break
                    if (t.uri in existingUris || t.id in servedVault) continue
                    val aLow = t.primaryArtistName.trim().lowercase(Locale.US)
                    if (aLow in mutedArtists || aLow in cooldownArtists) continue
                    if (!MoodDialMatrix.isCleanArtist(t.primaryArtistName)) continue
                    if (SpotifyPrefsStore.isTrackBanned(appCtx, t.name, t.primaryArtistName)) continue
                    if (!MoodDialMatrix.isCleanTrack(t.name, t.durationMs, plan.allowLongPieces, plan.allowRemixes, preset)) continue
                    if (!MoodDialMatrix.isGloballyCleanTrack(t.name, t.primaryArtistName, t.albumName, preset)) continue
                    if (customQ.isNullOrBlank()) {
                        if (!MoodDialMatrix.isTrackAllowedForPreset(preset, t.name, t.primaryArtistName, t.albumName, plan.window, fromVerifiedSource = (t.id in verifiedRefillIds), microSlot = plan.microSlot, isCar = isCarRouteNow(appCtx), isRain = plan.isRain)) continue
                        if (!MoodDialMatrix.isArtistGenreAllowedForPreset(preset, artistGenresCache.get(t.primaryArtistId) ?: emptySet())) continue
                    } else {
                        if (!MoodDialMatrix.isArtistGenreGloballyAllowed(artistGenresCache.get(t.primaryArtistId) ?: emptySet())) continue
                    }
                    val root = MoodDialMatrix.normalizeTitleRoot(t.name)
                    if (root.isNotBlank() && root in existingRoots) continue
                    if ((usedArtists[t.primaryArtistId] ?: 0) >= maxPerArtist) continue
                    val albKey = t.albumName.trim().lowercase(Locale.US)
                    if (albKey.length >= 4 && (usedAlbums[albKey] ?: 0) >= 2) continue
                    added.add(t)
                    existingUris.add(t.uri)
                    if (root.isNotBlank()) existingRoots.add(root)
                    usedArtists[t.primaryArtistId] = (usedArtists[t.primaryArtistId] ?: 0) + 1
                    if (albKey.length >= 4) usedAlbums[albKey] = (usedAlbums[albKey] ?: 0) + 1
                }
                if (added.isNotEmpty()) {
                    val (ok, _) = appendPlaylistItems(token, playlistId, added.map { it.uri })
                    DriveDiagnosticsLog.record(appCtx, "AUTO_REFILL", "preset=${preset.shortLabel} added=${added.size} ok=$ok", channel = DiagChannel.BRAIN)
                    if (ok) {
                        lastAutoRefillMs = System.currentTimeMillis()
                        // BeatWall v31.0: Real-Play History — rolling appended tracks recorded only when actually played.
                        val merged = (currentQueue + added.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) }).takeLast(60)
                        publishActiveQueue(appCtx, "Up Next · ${preset.shortLabel}", merged)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                isAutoRefilling.set(false)
            }
        }
    }

    /** BeatWall v28.2 — Injects a single track into Spotify's live playback queue (POST /v1/me/player/queue). */
    private fun enqueueTrackToLiveQueue(token: String, trackUri: String, deviceId: String?): Boolean {
        val encUri = try { URLEncoder.encode(trackUri, "UTF-8") } catch (_: Exception) { return false }
        val devPart = if (!deviceId.isNullOrBlank()) {
            val encDev = try { URLEncoder.encode(deviceId, "UTF-8") } catch (_: Exception) { deviceId }
            "&device_id=$encDev"
        } else ""
        val (code, _) = apiSend(
            token,
            "POST",
            "https://api.spotify.com/v1/me/player/queue?uri=$encUri$devPart",
            ""
        )
        return code in 200..299
    }

    /** BeatWall v28.3 — Reads Spotify's live queue length ONLY if currently_playing or queue overlaps BeatWall's URIs. */
    private fun fetchLiveQueueRemainingCount(token: String, expectedUris: Set<String>): Int? {
        val body = apiGet(token, "https://api.spotify.com/v1/me/player/queue") ?: return null
        return try {
            val root = JSONObject(body)
            val curUri = root.optJSONObject("currently_playing")?.optString("uri", "").orEmpty()
            val queueArr = root.optJSONArray("queue") ?: return null
            var overlaps = curUri.isNotBlank() && curUri in expectedUris
            if (!overlaps) {
                for (i in 0 until queueArr.length()) {
                    val qUri = queueArr.optJSONObject(i)?.optString("uri", "").orEmpty()
                    if (qUri.isNotBlank() && qUri in expectedUris) {
                        overlaps = true
                        break
                    }
                }
            }
            if (!overlaps) null else queueArr.length()
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * BeatWall v28.2 — Quiet Background Pre-Warmer:
     * Keeps 1 fresh, full-brain 24-track roll ready in memory for Auto-Pilot (or Car default) so the next
     * widget or Android Auto tap starts playing in < 1 second even in highway dead zones.
     */
    fun scheduleBackgroundPreWarm(context: Context, delayMs: Long = 3000L) {
        // BeatWall v31.7.4 — Disabled automatic background PREWARM to protect Spotify Development Mode quota
        // (live logs showed 7 background prewarms burning ~100+ API calls with 0 instant hits, triggering HTTP 429).
        if (!ENABLE_BG_PREWARM) return
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (!SpotifyPrefsStore.isConnected(appCtx)) return
        if (isLowBatteryOrPowerSaver(appCtx)) return
        if (isQuotaExceededCooldown(appCtx) || isNetworkChoked() || !hasValidatedInternet(appCtx)) return
        // BeatWall v31.5.8: Prewarm BeatFlow only at a calm 5-min cadence to stay well under Spotify API limits
        val topIds = listOf(MoodPreset.AUTO_PILOT.id)
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastPreWarmAttemptAtMs < 5L * 60L * 1000L) return
        if (nowMs - lastLiveRollAtMs < 20_000L && delayMs < 10_000L) return
        val targetPrewarmSlot = MoodDialMatrix.detectMicroSlotForPrewarm(appCtx)
        val liveWinName = targetPrewarmSlot.name
        val staleId = topIds.firstOrNull { id ->
            val ex = preWarmedRolls[id]
            ex == null || ex.windowName != liveWinName || nowMs - ex.createdAtMs >= PREWARM_TTL_MS / 2
        } ?: return
        if (!isPreWarming.compareAndSet(false, true)) return
        lastPreWarmAttemptAtMs = nowMs

        appIoScope.launch {
            try {
                val isCarEarly = SpotifyPrefsStore.getRecentAudioRouteContext(appCtx) == "CAR"
                val effectiveDelay = if (isCarEarly) maxOf(delayMs, 12_000L) else delayMs
                if (effectiveDelay > 0L) delay(effectiveDelay)
                if (isLowBatteryOrPowerSaver(appCtx) || isQuotaExceededCooldown()) return@launch
                val token = SpotifyAuthManager.getValidAccessToken(appCtx) ?: return@launch
                val preset = MoodPreset.fromId(staleId)
                val pwTargetSlot = MoodDialMatrix.detectMicroSlotForPrewarm(appCtx)
                var plan = MoodDialMatrix.buildRollPlan(appCtx, preset, overrideMicroSlot = pwTargetSlot)
                var pwAiDirective: AutoPilotAiDirective? = null
                val isCarRoute = SpotifyPrefsStore.getRecentAudioRouteContext(appCtx) == "CAR"
                DriveDiagnosticsLog.record(appCtx, "PREWARM", "Start ${preset.shortLabel} slot=${pwTargetSlot.name} (car=$isCarRoute)", channel = DiagChannel.BRAIN)
                val targetCount = if (plan.window == CircadianWindow.SLEEP_SANCTUARY && preset == MoodPreset.AUTO_PILOT && !isCarRoute) {
                    TARGET_TRACKS_SLEEP
                } else {
                    TARGET_TRACKS_NORMAL
                }
                val sleepNote = if (targetCount == TARGET_TRACKS_SLEEP) " · ~35m Sleep Arc" else ""
                val pureExplorer = SpotifyPrefsStore.isPureExplorer(appCtx)
                val localVaultIds = SpotifyPrefsStore.getServedTrackIds(appCtx)
                val mutedArtists = SpotifyPrefsStore.getMutedArtists(appCtx) + SpotifyPrefsStore.getCooledDownArtists(appCtx)

                var recentIds: Set<String> = emptySet()
                var likedIds: Set<String> = emptySet()
                var miningRes = PlaylistMiningResult(emptyList(), emptyMap(), emptyMap())
                val pwAlbumCollected = java.util.Collections.synchronizedList(ArrayList<SpotifyTrackCandidate>())
                val pwAiExtraCollected = java.util.Collections.synchronizedList(ArrayList<SpotifyTrackCandidate>())
                val pwBaseSearchCollected = java.util.Collections.synchronizedList(ArrayList<SpotifyTrackCandidate>())
                val pwAlbumSeed = MoodDialMatrix.albumQueriesForPreset(preset, pwTargetSlot).shuffled().take(1)
                val pwSem = Semaphore(if (isCarRoute) 2 else 4)
                withTimeoutOrNull(8_000L) {
                coroutineScope {
                    val recDef = async(Dispatchers.IO) { pwSem.withPermit { recentIds = fetchRecentlyPlayedIds(token) } }
                    val likedDef = async(Dispatchers.IO) {
                        if (pureExplorer) pwSem.withPermit { likedIds = fetchLikedTracksCached(appCtx, token).map { it.id }.toSet() }
                    }
                    val plDef = async(Dispatchers.IO) {
                        miningRes = mineCommunityPlaylistsWithCoOccurrence(token, plan.playlistQueries, maxPlaylists = 2, presetFilter = preset, isMorningSacred = (plan.window == CircadianWindow.DAWN_WAKEUP || plan.window == CircadianWindow.MORNING_FOCUS), sem = pwSem)
                    }
                    val albDefs = pwAlbumSeed.map { q ->
                        async(Dispatchers.IO) { pwSem.withPermit { pwAlbumCollected.addAll(searchAlbumsAndFetchTracks(token, q, limit = 2)) } }
                    }
                    val pwAiDef = async(Dispatchers.IO) {
                        val dir = if (!isNetworkChoked()) AiDjBrain.planMoodDirective(appCtx, preset, overrideMicroSlot = pwTargetSlot) else null
                        pwAiDirective = dir
                        if (dir != null && dir.extraQueries.isNotEmpty()) {
                            coroutineScope {
                                dir.extraQueries.take(2).map { aiQ ->
                                    async(Dispatchers.IO) {
                                        pwSem.withPermit { pwAiExtraCollected.addAll(searchTracks(token, aiQ, 0)) }
                                    }
                                }.awaitAll()
                            }
                        }
                    }
                    val searchDefs = plan.queries.take(4).map { spec ->
                        async(Dispatchers.IO) { pwSem.withPermit { pwBaseSearchCollected.addAll(searchTracks(token, spec.query, spec.offset)) } }
                    }
                    recDef.await()
                    likedDef.await()
                    plDef.await()
                    albDefs.awaitAll()
                    searchDefs.awaitAll()
                    pwAiDef.await()
                }
                }
                val albumFound: List<SpotifyTrackCandidate> = pwAlbumCollected.toList()
                val searchFound: List<SpotifyTrackCandidate> = pwAiExtraCollected.toList() + pwBaseSearchCollected.toList()
                pwAiDirective?.let { dir ->
                    if (preset == MoodPreset.AUTO_PILOT && dir.djBadge.isNotBlank()) {
                        plan = plan.copy(dnaSummary = dir.djBadge)
                    }
                }

                val pwVerifiedIds = (miningRes.tracks + albumFound).map { it.id }.toHashSet()
                if (isQuotaExceededCooldown()) return@launch
                val candidates = (miningRes.tracks + albumFound + searchFound).distinctBy { it.id }
                if (candidates.isEmpty()) return@launch
                fetchArtistGenresBatch(token, candidates.map { it.primaryArtistId }.distinct().take(50))

                val usedIds = HashSet<String>()
                val usedRoots = HashSet<String>()
                val artistCounts = HashMap<String, Int>()
                val albumCounts = HashMap<String, Int>()
                val picked = ArrayList<SpotifyTrackCandidate>(targetCount)

                val ranked = candidates.map { cand ->
                    val tCo = miningRes.trackCoOccurrence[cand.id] ?: 0
                    val aCo = miningRes.artistCoOccurrence[cand.primaryArtistId] ?: 0
                    cand to (Random.nextFloat() + (maxOf(0, tCo - 1) * 0.35f) + (if (aCo >= 2) 0.14f else 0f))
                }.sortedByDescending { it.second }.map { it.first }

                val pwHeadroomTarget = if (SpotifyPrefsStore.isAiDjEnabled(appCtx)) minOf(30, targetCount + 10) else targetCount
                for (t in ranked) {
                    if (picked.size >= pwHeadroomTarget) break
                    if (t.id in usedIds || t.id in recentIds || SpotifyPrefsStore.isServedTrack(localVaultIds, t.id, t.name)) continue
                    if (pureExplorer && t.id in likedIds) continue
                    if (t.primaryArtistName.trim().lowercase(Locale.US) in mutedArtists) continue
                    if (!MoodDialMatrix.isCleanArtist(t.primaryArtistName)) continue
                    if (SpotifyPrefsStore.isTrackBanned(appCtx, t.name, t.primaryArtistName)) continue
                    if (!MoodDialMatrix.isCleanTrack(t.name, t.durationMs, plan.allowLongPieces, plan.allowRemixes, preset)) continue
                    if (!MoodDialMatrix.isTrackAllowedForPreset(preset, t.name, t.primaryArtistName, t.albumName, plan.window, fromVerifiedSource = (t.id in pwVerifiedIds), microSlot = plan.microSlot, isCar = isCarRoute, isRain = plan.isRain)) continue
                    if (!MoodDialMatrix.isArtistGenreAllowedForPreset(preset, artistGenresCache.get(t.primaryArtistId) ?: emptySet())) continue
                    val root = MoodDialMatrix.normalizeTitleRoot(t.name)
                    if (root.isNotBlank() && root in usedRoots) continue
                    if ((artistCounts[t.primaryArtistId] ?: 0) >= 2) continue
                    val albKey = t.albumName.trim().lowercase(Locale.US)
                    if (albKey.length >= 4 && (albumCounts[albKey] ?: 0) >= 1) continue
                    picked.add(t)
                    usedIds.add(t.id)
                    if (root.isNotBlank()) usedRoots.add(root)
                    artistCounts[t.primaryArtistId] = (artistCounts[t.primaryArtistId] ?: 0) + 1
                    if (albKey.length >= 4) albumCounts[albKey] = (albumCounts[albKey] ?: 0) + 1
                }

                if (picked.size >= minOf(targetCount, 8)) {
                    val pwPhys = ReccoBeatsClient.fetchAudioFeaturesBatch(picked.map { it.id }, timeoutMs = 1_200)
                    val pwArc = when (preset) {
                        MoodPreset.SOOTHING, MoodPreset.UNPLUGGED -> DjArcMode.WIND_DOWN
                        MoodPreset.ENERGETIC, MoodPreset.DJ_EDM, MoodPreset.MASHUPS, MoodPreset.SHAKTI_TANDAV, MoodPreset.VEDIC_MANTRAS, MoodPreset.SAMBALPURI -> DjArcMode.BUILD_PEAK
                        else -> DjArcMode.CRUISE
                    }
                    val pwIsSleep = plan.window == CircadianWindow.SLEEP_SANCTUARY && preset == MoodPreset.AUTO_PILOT && !isCarRoute
                    val pwGated = enforceEnergyPhysicsGate(appCtx, picked, pwPhys, preset, pwIsSleep)
                    val pwBp = DjSearchBlueprint(
                        rawQuery = "${preset.shortLabel} (${plan.dnaSummary})",
                        cleanQuery = preset.shortLabel,
                        intent = "VIBE",
                        spotifyOperatorQueries = emptyList(),
                        spotifyBroadQueries = emptyList(),
                        ytMusicQuery = preset.shortLabel,
                        allowRemixesMashups = plan.allowRemixes,
                        excludeTerms = emptyList(),
                        arcMode = pwArc,
                        wallpaperMood = preset,
                        djBadge = plan.dnaSummary,
                        needsGroqPass2 = true,
                        sourceTier = "PreWarm"
                    )
                    val pwIsMorningSacred = (plan.window == CircadianWindow.DAWN_WAKEUP || plan.window == CircadianWindow.MORNING_FOCUS)
                    var pwAiNote = ""
                    val pwCurated = AiDjBrain.curateTracklistWithGroq(
                        appCtx, pwBp, pwGated, pwPhys,
                        isMorningSacred = pwIsMorningSacred,
                        saveNote = false,
                        overrideMicroSlot = pwTargetSlot,
                        onNote = { pwAiNote = it }
                    )
                    val pwArced = ReccoBeatsClient.sequenceDjArc(pwCurated, pwPhys, pwArc, pwIsSleep)
                    val pwIsMultiLang = preset == MoodPreset.AUTO_PILOT && !plan.microSlot.isSacredLocked &&
                        plan.microSlot != MicroSlot.EVENING_SAMBALPURI_5PM && !pwIsSleep
                    val pwVaried = if (pwIsMultiLang) interleaveLanguageBuckets(pwArced) else pwArced
                    val pwFinalMut = separateAdjacentArtists(pwVaried).take(targetCount).toMutableList()
                    val pwNeedsFierceVedic = preset == MoodPreset.VEDIC_MANTRAS ||
                        (preset == MoodPreset.AUTO_PILOT && plan.microSlot == MicroSlot.MORNING_SHAKTI_8AM && isCarRoute)
                    if (pwNeedsFierceVedic && pwFinalMut.size >= 2 && !MoodDialMatrix.isFierceVedicStotram(pwFinalMut[0].name, pwFinalMut[0].primaryArtistName, pwFinalMut[0].albumName)) {
                        val fIdx = pwFinalMut.indexOfFirst { MoodDialMatrix.isFierceVedicStotram(it.name, it.primaryArtistName, it.albumName) }
                        if (fIdx > 0) {
                            val op = pwFinalMut.removeAt(fIdx)
                            pwFinalMut.add(0, op)
                        }
                    }
                    val pwFinal: List<SpotifyTrackCandidate> = pwFinalMut
                    if (preWarmedRolls.size >= 3 && !preWarmedRolls.containsKey(preset.id)) {
                        val oldest = preWarmedRolls.entries.minByOrNull { it.value.createdAtMs }?.key
                        if (oldest != null) preWarmedRolls.remove(oldest)
                    }
                    val savedWarm = PreWarmedRoll(
                        presetId = preset.id,
                        tracks = pwFinal,
                        dnaSummary = plan.dnaSummary,
                        sleepNote = sleepNote,
                        pureExplorer = pureExplorer,
                        isCarRoute = isCarRoute,
                        windowName = pwTargetSlot.name,
                        createdAtMs = System.currentTimeMillis(),
                        aiNote = pwAiNote
                    )
                    preWarmedRolls[preset.id] = savedWarm
                    savePreWarmedRollToDisk(appCtx, savedWarm)
                    SpotifyPrefsStore.saveCachedMoodQueue(
                        appCtx,
                        offlineCacheKey(appCtx, preset, overrideSlot = pwTargetSlot),
                        pwFinal.map { Triple(it.uri, it.name, it.primaryArtistName) }
                    )
                }
            } catch (_: Throwable) {
            } finally {
                isPreWarming.set(false)
            }
        }
    }

    private fun appendPlaylistItems(token: String, playlistId: String, uris: List<String>): Pair<Boolean, String> {
        val arr = JSONArray()
        for (u in uris) arr.put(u)
        val payload = JSONObject().put("uris", arr).toString()
        val (itemsCode, _) = apiSend(
            token,
            "POST",
            "https://api.spotify.com/v1/playlists/$playlistId/items",
            payload
        )
        if (itemsCode in 200..299) return Pair(true, "OK")
        if (itemsCode == 404 || itemsCode == 405) {
            val (tracksCode, _) = apiSend(
                token,
                "POST",
                "https://api.spotify.com/v1/playlists/$playlistId/tracks",
                payload
            )
            if (tracksCode in 200..299) return Pair(true, "OK")
            return Pair(false, "HTTP $tracksCode")
        }
        return Pair(false, "HTTP $itemsCode")
    }

    private fun replacePlaylistItems(token: String, playlistId: String, uris: List<String>): Pair<Boolean, String> {
        val arr = JSONArray()
        for (u in uris) arr.put(u)
        val payload = JSONObject().put("uris", arr).toString()

        // Feb 2026 Spotify Web API: PUT /v1/playlists/{id}/items (retries handled cleanly inside apiSend)
        val (itemsCode, _) = apiSend(
            token,
            "PUT",
            "https://api.spotify.com/v1/playlists/$playlistId/items",
            payload
        )
        if (itemsCode in 200..299) return Pair(true, "OK")

        // Fallback to legacy /tracks only if /items returned 404/405
        if (itemsCode == 404 || itemsCode == 405) {
            val (tracksCode, _) = apiSend(
                token,
                "PUT",
                "https://api.spotify.com/v1/playlists/$playlistId/tracks",
                payload
            )
            if (tracksCode in 200..299) return Pair(true, "OK")
            return Pair(false, "HTTP $tracksCode")
        }
        return Pair(false, "HTTP $itemsCode")
    }

    @Volatile private var lastConnectUsedCache: Boolean = false
    @Volatile private var lastConnectTargetIsHomeSpeaker: Boolean = false
    @Volatile private var lastConnectTargetName: String = ""

    private fun isSpotifyPlayingAny(context: Context): Boolean {
        val ctrl = findActiveControllerForPackage(context, PKG_SPOTIFY)
        val st = ctrl?.playbackState?.state
        if (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING) return true
        val live = MediaSessionTracker.getInstance(context).getCurrentState()
        return live != null && live.isPlaying && live.packageName == PKG_SPOTIFY
    }

    private suspend fun waitForLocalSpotifyPlaying(context: Context, maxWaitMs: Long = 1_800L): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < maxWaitMs) {
            if (isSpotifyPlayingAny(context)) return true
            delay(250L)
        }
        return isSpotifyPlayingAny(context)
    }

    private suspend fun waitForRolledQueuePlaying(
        context: Context,
        maxWaitMs: Long = 1_800L,
        requireQueueMatch: Boolean = true
    ): Boolean {
        val start = System.currentTimeMillis()
        val mustMatchQueue = requireQueueMatch && activeQueueItems.isNotEmpty()
        while (System.currentTimeMillis() - start < maxWaitMs) {
            if (if (mustMatchQueue) isSpotifyPlayingRolledQueue(context) else isSpotifyPlayingAny(context)) {
                return true
            }
            delay(250L)
        }
        return if (mustMatchQueue) isSpotifyPlayingRolledQueue(context) else isSpotifyPlayingAny(context)
    }

    private fun tryStartPlaybackWithDeviceDiscovery(
        token: String,
        contextUri: String,
        offsetIndex: Int? = null
    ): Boolean {
        val json = JSONObject().put("context_uri", contextUri)
        if (offsetIndex != null && offsetIndex >= 0) {
            json.put("offset", JSONObject().put("position", offsetIndex))
        }
        val bodyStr = json.toString()

        val allowHomeSpeakerFollow = shouldAllowActiveHomeSpeakerFollow()
        // Fast-path (Car / Buds / AA): 1-shot PUT using cached S23 Ultra device ID (~250ms, skips GET /devices!)
        val cachedId = if (!allowHomeSpeakerFollow) lastKnownPhoneDeviceId else null
        if (!cachedId.isNullOrBlank()) {
            val encCached = try { URLEncoder.encode(cachedId, "UTF-8") } catch (_: Exception) { cachedId }
            val (fastCode, _) = apiSend(
                token,
                "PUT",
                "https://api.spotify.com/v1/me/player/play?device_id=$encCached",
                bodyStr
            )
            if (fastCode in 200..299) {
                lastConnectUsedCache = true
                lastConnectTargetIsHomeSpeaker = false
                lastConnectTargetName = "cached_phone"
                if (offsetIndex == null) {
                    appIoScope.launch {
                        try { enforceLinearPlaybackModes(token, cachedId) } catch (_: Throwable) {}
                    }
                }
                return true
            }
            lastKnownPhoneDeviceId = null
        }

        // BeatWall v31.7.10 — Smart Follow Active Home Alexa when at home (Car/Buds/Hostel Echo strictly locked to Phone)
        val targetDevice = findTargetPlaybackDevice(token, allowHomeSpeakerFollow) ?: return false
        val phoneId = targetDevice.first
        if (!targetDevice.second) {
            lastKnownPhoneDeviceId = phoneId
        }
        val encId = try { URLEncoder.encode(phoneId, "UTF-8") } catch (_: Exception) { phoneId }
        val (devCode, _) = apiSend(
            token,
            "PUT",
            "https://api.spotify.com/v1/me/player/play?device_id=$encId",
            bodyStr
        )
        if (devCode in 200..299) {
            lastConnectUsedCache = false
            lastConnectTargetIsHomeSpeaker = targetDevice.second
            lastConnectTargetName = if (targetDevice.second) "home_speaker" else "phone"
            if (offsetIndex == null) {
                appIoScope.launch {
                    try { enforceLinearPlaybackModes(token, phoneId) } catch (_: Throwable) {}
                }
            }
            return true
        }
        return false
    }

    /**
     * BeatWall v27.2 — True Background Android 14/15 Cold-Start Spotify Wake Engine.
     * Bypasses Background Activity Launch (BAL) restrictions on locked phones / Android Auto by binding
     * directly to Spotify's exported MediaBrowserService & dispatching targeted MEDIA_BUTTON wake events.
     */
    private fun getCurrentSpotifyTitleNorm(context: Context): String {
        val ctrlTitle = findActiveControllerForPackage(context, PKG_SPOTIFY)
            ?.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
            ?.trim()?.lowercase(Locale.US).orEmpty()
        if (ctrlTitle.isNotBlank()) return ctrlTitle
        val live = MediaSessionTracker.getInstance(context).getCurrentState()
        return if (live != null && live.packageName == PKG_SPOTIFY) {
            live.title.trim().lowercase(Locale.US)
        } else ""
    }

    private fun isSpotifyPlayingRolledQueue(context: Context): Boolean {
        if (!isSpotifyPlayingAny(context)) return false
        val liveTitle = getCurrentSpotifyTitleNorm(context)
        if (liveTitle.isBlank()) return false
        return isTrackInActiveQueue(context, liveTitle)
    }

    private suspend fun wakeAndPlaySpotifyContext(
        context: Context,
        token: String,
        contextUri: String,
        playlistId: String,
        offsetIndex: Int? = null
    ): Boolean {
        val wakeStartMs = System.currentTimeMillis()
        val maxWakeBudgetMs = 10_500L
        val wasPlayingBeforeWake = isSpotifyPlayingAny(context)
        val pausedTitleBeforeWake = if (!wasPlayingBeforeWake) getCurrentSpotifyTitleNorm(context) else ""
        val requireQueueMatch = (offsetIndex == null)

        // 1. Instant Spotify Connect (cached phone ID -> ~250ms, ZERO UI flash)
        // v31.9.2: Verify phone actually switched onto the rolled queue (kills Phantom 204 & stale-track pass-through!)
        if (tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)) {
            val isHome = lastConnectTargetIsHomeSpeaker
            val usedCache = lastConnectUsedCache
            val devTag = lastConnectTargetName
            val verified = isHome || waitForRolledQueuePlaying(context, 1_800L, requireQueueMatch)
            if (verified) {
                pendingBgWakeContextUri = ""
                pendingBgWakeAtMs = 0L
                DriveDiagnosticsLog.record(
                    context,
                    "WAKE_STEP",
                    "step=1_connect_ok cached=$usedCache dev=$devTag verified=true",
                    channel = DiagChannel.BRAIN
                )
                return true
            }
            // Phantom HTTP 204 — cloud accepted PUT /play, but phone Spotify stayed silent or on stale track!
            lastKnownPhoneDeviceId = null
            DriveDiagnosticsLog.record(
                context,
                "WAKE_STEP",
                "step=1_connect_phantom cached=$usedCache dev=$devTag -> falling_through",
                flushNow = true,
                channel = DiagChannel.BRAIN
            )
        }

        // 2. Active MediaController background wake — retry Connect within budget
        val spCtrl = findActiveControllerForPackage(context, PKG_SPOTIFY)
        if (spCtrl != null && (System.currentTimeMillis() - wakeStartMs) < maxWakeBudgetMs) {
            try {
                if (offsetIndex == null) {
                    spCtrl.transportControls.playFromUri(Uri.parse(contextUri), null)
                } else {
                    spCtrl.transportControls.play()
                }
                val ctrlDelays = longArrayOf(550L, 900L, 1100L)
                for (attempt in ctrlDelays.indices) {
                    if ((System.currentTimeMillis() - wakeStartMs) >= maxWakeBudgetMs) break
                    delay(ctrlDelays[attempt])
                    if (tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)) {
                        if (lastConnectTargetIsHomeSpeaker || waitForRolledQueuePlaying(context, 1_500L, requireQueueMatch)) {
                            pendingBgWakeContextUri = ""
                            pendingBgWakeAtMs = 0L
                            DriveDiagnosticsLog.record(context, "WAKE_STEP", "step=2_ctrl_connect_ok try=${attempt + 1}", channel = DiagChannel.BRAIN)
                            return true
                        }
                        lastKnownPhoneDeviceId = null
                    }
                    if (offsetIndex == null && isSpotifyPlayingRolledQueue(context)) {
                        pendingBgWakeContextUri = ""
                        pendingBgWakeAtMs = 0L
                        DriveDiagnosticsLog.record(context, "WAKE_STEP", "step=2_ctrl_verified_ok try=${attempt + 1}", channel = DiagChannel.BRAIN)
                        return true
                    }
                }
            } catch (_: Throwable) {
            }
        }

        // 3. Silent background wake (MediaBrowserService + MEDIA_BUTTON) + verified Connect retries
        var wokeViaBrowser = false
        if ((System.currentTimeMillis() - wakeStartMs) < maxWakeBudgetMs) {
            // v31.9.2 Pre-Wake Manual-Play Guard: ONLY abort BEFORE sending MEDIA_BUTTON if user manually
            // started a brand-new track (NOT the stale paused track from last night, and NEVER after our own wake!).
            val liveBeforeStep3 = getCurrentSpotifyTitleNorm(context)
            if (!wasPlayingBeforeWake &&
                offsetIndex == null &&
                isSpotifyPlayingAny(context) &&
                !isSpotifyPlayingRolledQueue(context) &&
                liveBeforeStep3.isNotBlank() &&
                liveBeforeStep3 != pausedTitleBeforeWake
            ) {
                DriveDiagnosticsLog.record(context, "WAKE_STEP", "step=ABORT_MANUAL_PLAY stage=3_prewake", flushNow = true, channel = DiagChannel.BRAIN)
                return true
            }
            wokeViaBrowser = wakeSpotifyViaMediaBrowser(context, contextUri, offsetIndex)
            if (!wokeViaBrowser) {
                sendTargetedMediaPlayButton(context, PKG_SPOTIFY)
            }
            val bgDelays = longArrayOf(600L, 1000L, 1200L, 1400L)
            for (attempt in bgDelays.indices) {
                if ((System.currentTimeMillis() - wakeStartMs) >= maxWakeBudgetMs) break
                delay(bgDelays[attempt])
                if (tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)) {
                    if (lastConnectTargetIsHomeSpeaker || waitForRolledQueuePlaying(context, 1_500L, requireQueueMatch)) {
                        pendingBgWakeContextUri = ""
                        pendingBgWakeAtMs = 0L
                        DriveDiagnosticsLog.record(context, "WAKE_STEP", "step=3_bg_connect_ok browser=$wokeViaBrowser try=${attempt + 1}", channel = DiagChannel.BRAIN)
                        return true
                    }
                    lastKnownPhoneDeviceId = null
                }
                if (offsetIndex == null && isSpotifyPlayingRolledQueue(context)) {
                    pendingBgWakeContextUri = ""
                    pendingBgWakeAtMs = 0L
                    DriveDiagnosticsLog.record(context, "WAKE_STEP", "step=3_bg_verified_ok browser=$wokeViaBrowser try=${attempt + 1}", channel = DiagChannel.BRAIN)
                    return true
                }
            }
        }

        // 4. Last-resort direct playlist wake — skipped while in Android Auto or screen off (Android 15-17 BAL blocks it)
        val screenInteractive = try {
            (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive == true
        } catch (_: Throwable) {
            false
        }
        if (BeatWallAutoMediaService.isAndroidAutoConnectedNow || !screenInteractive) {
            pendingBgWakeContextUri = contextUri
            pendingBgWakeAtMs = System.currentTimeMillis()
            DriveDiagnosticsLog.record(
                context,
                "WAKE_STEP",
                "step=SKIP_4_BG aa=${BeatWallAutoMediaService.isAndroidAutoConnectedNow} scr=$screenInteractive browser=$wokeViaBrowser",
                flushNow = true,
                channel = DiagChannel.BRAIN
            )
            return false
        }
        launchSpotifyPlaylist(context, playlistId)
        var lockedIn = false
        for (attempt in 0 until 5) {
            delay(350L)
            if (tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)) {
                lockedIn = true
                break
            }
        }
        val playingNow = lockedIn || (offsetIndex == null && isSpotifyPlayingRolledQueue(context))
        if (playingNow) {
            pendingBgWakeContextUri = ""
            pendingBgWakeAtMs = 0L
            DriveDiagnosticsLog.record(context, "WAKE_STEP", "step=4_launch_ok locked=$lockedIn", channel = DiagChannel.BRAIN)
            returnToHomeScreen(context)
        } else {
            val stFinal = findActiveControllerForPackage(context, PKG_SPOTIFY)?.playbackState?.state
            DriveDiagnosticsLog.record(context, "WAKE_STEP", "step=ALL_FAILED ctrl=${spCtrl != null} browser=$wokeViaBrowser stFinal=$stFinal", flushNow = true, channel = DiagChannel.BRAIN)
        }
        return playingNow
    }

    private suspend fun wakeSpotifyViaMediaBrowser(
        context: Context,
        contextUri: String,
        offsetIndex: Int?
    ): Boolean {
        val appCtx = context.applicationContext
        val component = try {
            val intent = Intent("android.media.browse.MediaBrowserService").setPackage(PKG_SPOTIFY)
            val si = appCtx.packageManager.queryIntentServices(intent, 0).firstOrNull()?.serviceInfo
            if (si != null) ComponentName(si.packageName, si.name) else null
        } catch (_: Throwable) {
            null
        } ?: return false

        val mainHandler = Handler(Looper.getMainLooper())
        val done = CompletableDeferred<Boolean>()
        var browserRef: MediaBrowserCompat? = null

        mainHandler.post {
            try {
                val cb = object : MediaBrowserCompat.ConnectionCallback() {
                    override fun onConnected() {
                        try {
                            val b = browserRef
                            if (b != null && b.isConnected) {
                                val ctrl = MediaControllerCompat(appCtx, b.sessionToken)
                                if (offsetIndex == null) {
                                    ctrl.transportControls.playFromUri(Uri.parse(contextUri), null)
                                } else {
                                    ctrl.transportControls.play()
                                }
                                if (!done.isCompleted) done.complete(true)
                                return
                            }
                        } catch (_: Throwable) {
                        }
                        if (!done.isCompleted) done.complete(false)
                    }

                    override fun onConnectionFailed() {
                        if (!done.isCompleted) done.complete(false)
                    }

                    override fun onConnectionSuspended() {
                        if (!done.isCompleted) done.complete(false)
                    }
                }
                val browser = MediaBrowserCompat(appCtx, component, cb, null)
                browserRef = browser
                browser.connect()
            } catch (_: Throwable) {
                if (!done.isCompleted) done.complete(false)
            }
        }

        val ok = withTimeoutOrNull(950L) { done.await() } ?: false
        mainHandler.postDelayed({
            try {
                browserRef?.disconnect()
            } catch (_: Throwable) {
            }
        }, 1200L)
        return ok
    }

    private fun sendTargetedMediaPlayButton(context: Context, pkg: String): Boolean {
        val appCtx = context.applicationContext
        val component = try {
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(pkg)
            val ri = appCtx.packageManager.queryBroadcastReceivers(intent, 0).firstOrNull()?.activityInfo
            if (ri != null) ComponentName(ri.packageName, ri.name) else null
        } catch (_: Throwable) {
            null
        } ?: return false

        return try {
            val now = android.os.SystemClock.uptimeMillis()
            val down = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                this.component = component
                putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
            }
            val up = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                this.component = component
                putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(now, now + 20L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
            }
            appCtx.sendBroadcast(down)
            appCtx.sendBroadcast(up)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** Ensures Spotify plays our DJ-sequenced BeatWall MoodDial linearly (no accidental Shuffle or Repeat-One). */
    private fun enforceLinearPlaybackModes(token: String, deviceId: String?) {
        val devParam = if (!deviceId.isNullOrBlank()) {
            val enc = try { URLEncoder.encode(deviceId, "UTF-8") } catch (_: Exception) { deviceId }
            "&device_id=$enc"
        } else {
            ""
        }
        try {
            apiSend(token, "PUT", "https://api.spotify.com/v1/me/player/shuffle?state=false$devParam", "")
        } catch (_: Throwable) {
        }
        try {
            apiSend(token, "PUT", "https://api.spotify.com/v1/me/player/repeat?state=off$devParam", "")
        } catch (_: Throwable) {
        }
    }

    /**
     * BeatWall v31.7.10 — Smart Follow Active Home Alexa gate:
     * True ONLY when phone is NOT in Android Auto / Car mode and NOT connected to Bluetooth audio (Buds/Car).
     */
    private fun shouldAllowActiveHomeSpeakerFollow(): Boolean {
        if (BeatWallAutoMediaService.isAndroidAutoConnectedNow) return false
        val ctx = appCtxRef ?: return false
        val route = SpotifyPrefsStore.getRecentAudioRouteContext(ctx)
        if (route == "CAR" || route == "BUDS") return false
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return true
        val hasExternalAudio = try {
            am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                    it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
            }
        } catch (_: Throwable) {
            false
        }
        return !hasExternalAudio
    }

    /** Returns Pair(deviceId, isHomeSpeaker). Never targets Hostel Echo, TVs, or Computers. */
    private fun findTargetPlaybackDevice(token: String, allowActiveHomeSpeaker: Boolean): Pair<String, Boolean>? {
        val body = apiGet(token, "https://api.spotify.com/v1/me/player/devices") ?: return null
        return try {
            val devices = JSONObject(body).optJSONArray("devices") ?: return null
            var activeHomeSpeakerId: String? = null
            var activeHomeSpeakerName = ""
            var activePhoneId: String? = null
            var anyPhoneId: String? = null
            for (i in 0 until devices.length()) {
                val d = devices.optJSONObject(i) ?: continue
                if (d.optBoolean("is_restricted", false)) continue
                val id = d.optString("id", "")
                if (id.isBlank()) continue
                val type = d.optString("type", "")
                val rawName = d.optString("name", "")
                val name = rawName.lowercase(Locale.US)
                val isActive = d.optBoolean("is_active", false)

                // Always hard-block Hostel Echo, TVs, and Computers
                if (name.contains("hostel") ||
                    type.equals("TV", ignoreCase = true) ||
                    type.equals("Computer", ignoreCase = true)
                ) continue

                val isSmartSpeaker = type.equals("Speaker", ignoreCase = true) ||
                    type.equals("CastAudio", ignoreCase = true) ||
                    name.contains("echo") || name.contains("alexa") ||
                    name.contains("all rooms") || name.contains("everywhere")
                if (isSmartSpeaker) {
                    if (allowActiveHomeSpeaker && isActive && activeHomeSpeakerId == null) {
                        activeHomeSpeakerId = id
                        activeHomeSpeakerName = rawName
                    }
                    continue
                }

                val isPhone = type.equals("Smartphone", ignoreCase = true) ||
                    type.equals("Automobile", ignoreCase = true) ||
                    name.contains("galaxy") || name.contains("samsung") || name.contains("s23")
                if (isPhone) {
                    if (isActive) activePhoneId = id
                    if (anyPhoneId == null) anyPhoneId = id
                }
            }
            if (!activeHomeSpeakerId.isNullOrBlank()) {
                appCtxRef?.let {
                    DriveDiagnosticsLog.record(it, "SMART_FOLLOW", "speaker='$activeHomeSpeakerName'", channel = DiagChannel.BRAIN)
                }
                return Pair(activeHomeSpeakerId, true)
            }
            val phone = activePhoneId ?: anyPhoneId ?: return null
            Pair(phone, false)
        } catch (_: Throwable) {
            null
        }
    }

    private fun findSmartphoneDeviceId(token: String): String? =
        findTargetPlaybackDevice(token, shouldAllowActiveHomeSpeakerFollow())?.first

    private fun launchSpotifyPlaylist(context: Context, playlistId: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:playlist:$playlistId")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage(PKG_SPOTIFY)
        }
        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
            try {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://open.spotify.com/playlist/$playlistId")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(webIntent)
            } catch (_: Throwable) {
            }
        }
    }

    private fun apiGet(token: String, urlStr: String): String? {
        if (isQuotaExceededCooldown()) return null
        var activeToken = token
        var authRetried = false
        var rateRetried = false
        var serverRetried = false
        for (attempt in 0..2) {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3800
                readTimeout = 3800
                setRequestProperty("Authorization", "Bearer $activeToken")
            }
            var retryAfterMs = 0L
            var shouldRetry = false
            val t0 = System.currentTimeMillis()
            try {
                val code = conn.responseCode
                val elapsed = System.currentTimeMillis() - t0
                if (code == 200) {
                    recordNetworkOutcome(elapsed, failed = false)
                    return conn.inputStream.bufferedReader().use { it.readText() }
                }
                if (code == 401 && !authRetried) {
                    val ctx = appCtxRef
                    val refreshed = if (ctx != null) SpotifyAuthManager.forceRefreshAccessTokenSync(ctx, activeToken) else null
                    if (!refreshed.isNullOrBlank()) {
                        activeToken = refreshed
                        authRetried = true
                        shouldRetry = true
                    } else {
                        return null
                    }
                } else if (code == 429) {
                    val errBody = try { conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty() } catch (_: Throwable) { "" }
                    val hdr = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 1L
                    if (errBody.contains("QUOTA_EXCEEDED", ignoreCase = true) || hdr > 4L) {
                        recordQuotaCooldown(hdr.coerceIn(60L, 14400L), "GET", hdr)
                        return null
                    }
                    if (!rateRetried) {
                        rateRetried = true
                        retryAfterMs = (hdr * 1000L).coerceIn(500L, 4_000L)
                        shouldRetry = true
                    } else {
                        return null
                    }
                } else if ((code == 502 || code == 503 || code == 504) && !serverRetried) {
                    serverRetried = true
                    retryAfterMs = 600L
                    shouldRetry = true
                } else {
                    return null
                }
            } catch (_: Throwable) {
                recordNetworkOutcome(System.currentTimeMillis() - t0, failed = true)
                return null
            } finally {
                conn.disconnect()
            }
            if (retryAfterMs > 0L) {
                try { Thread.sleep(retryAfterMs) } catch (_: InterruptedException) { return null }
            }
            if (!shouldRetry) return null
        }
        return null
    }

    private fun apiSend(token: String, method: String, urlStr: String, jsonBody: String): Pair<Int, String?> {
        if (isQuotaExceededCooldown()) return Pair(429, null)
        var activeToken = token
        var authRetried = false
        var rateRetried = false
        var serverRetried = false
        for (attempt in 0..2) {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                doOutput = true
                connectTimeout = 4500
                readTimeout = 4500
                setRequestProperty("Authorization", "Bearer $activeToken")
                if (jsonBody.isNotEmpty()) {
                    setRequestProperty("Content-Type", "application/json")
                } else {
                    setFixedLengthStreamingMode(0)
                }
            }
            var retryAfterMs = 0L
            var shouldRetry = false
            val t0 = System.currentTimeMillis()
            try {
                if (jsonBody.isNotEmpty()) {
                    conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                } else {
                    conn.outputStream.close()
                }
                val code = conn.responseCode
                val elapsed = System.currentTimeMillis() - t0
                if (code in 200..299) {
                    recordNetworkOutcome(elapsed, failed = false)
                }
                if (code == 401 && !authRetried) {
                    val ctx = appCtxRef
                    val refreshed = if (ctx != null) SpotifyAuthManager.forceRefreshAccessTokenSync(ctx, activeToken) else null
                    if (!refreshed.isNullOrBlank()) {
                        activeToken = refreshed
                        authRetried = true
                        shouldRetry = true
                    } else {
                        val body = try { conn.errorStream?.bufferedReader()?.use { it.readText() } } catch (_: Throwable) { null }
                        return Pair(401, body)
                    }
                } else if (code == 429) {
                    val errBody = try { conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty() } catch (_: Throwable) { "" }
                    val hdr = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 1L
                    if (errBody.contains("QUOTA_EXCEEDED", ignoreCase = true) || hdr > 4L) {
                        recordQuotaCooldown(hdr.coerceIn(60L, 14400L), method, hdr)
                        return Pair(429, errBody)
                    }
                    if (!rateRetried) {
                        rateRetried = true
                        retryAfterMs = (hdr * 1000L).coerceIn(500L, 4_000L)
                        shouldRetry = true
                    } else {
                        return Pair(429, errBody)
                    }
                } else if ((code == 502 || code == 503 || code == 504) && !serverRetried) {
                    serverRetried = true
                    retryAfterMs = 600L
                    shouldRetry = true
                } else {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() }
                    return Pair(code, body)
                }
            } catch (_: Throwable) {
                recordNetworkOutcome(System.currentTimeMillis() - t0, failed = true)
                return Pair(-1, null)
            } finally {
                conn.disconnect()
            }
            if (retryAfterMs > 0L) {
                try { Thread.sleep(retryAfterMs) } catch (_: InterruptedException) { return Pair(429, null) }
            }
            if (!shouldRetry) return Pair(429, null)
        }
        return Pair(429, null)
    }
}
