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
import android.net.Uri
import android.util.LruCache
import android.provider.MediaStore
import com.beatwall.lyrics.MediaListenerService
import com.beatwall.lyrics.MediaSessionTracker
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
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
    val durationMs: Long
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
    private const val TARGET_TRACKS_NORMAL = 24
    private const val TARGET_TRACKS_SLEEP = 8
    private const val PKG_SPOTIFY = "com.spotify.music"
    private const val AUTO_REFILL_COUNT = 12
    private const val AUTO_REFILL_COOLDOWN_MS = 5L * 60L * 1000L

    @Volatile var onActiveQueueChanged: ((String, List<QueueTrackItem>) -> Unit)? = null
    @Volatile private var activeQueueLabel: String = "Up Next"
    @Volatile private var activeQueueItems: List<QueueTrackItem> = emptyList()
    @Volatile private var lastAutoRefillMs: Long = 0L
    private val isAutoRefilling = AtomicBoolean(false)

    fun getActiveQueueSnapshot(context: Context): Pair<String, List<QueueTrackItem>> {
        if (activeQueueItems.isNotEmpty()) return Pair(activeQueueLabel, activeQueueItems)
        val (label, saved) = SpotifyPrefsStore.getActiveQueue(context)
        val mapped = saved.map { QueueTrackItem(it.first, it.second, it.third) }
        activeQueueLabel = label
        activeQueueItems = mapped
        return Pair(label, mapped)
    }

    private fun publishActiveQueue(context: Context, label: String, items: List<QueueTrackItem>) {
        activeQueueLabel = label
        activeQueueItems = items
        SpotifyPrefsStore.saveActiveQueue(context, label, items.map { Triple(it.uri, it.title, it.artist) })
        try {
            onActiveQueueChanged?.invoke(label, items)
        } catch (_: Throwable) {}
    }
    private const val PKG_YT_MUSIC = "com.google.android.apps.youtube.music"

    /** Shared application-lifetime IO scope for widgets, receivers, and trampoline activities (zero scope leaks). */
    val appIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Bounded in-memory metadata cache (max 200 tracks) for word-by-word lyrics lookup. */
    private val metaCache = LruCache<String, CachedTrackMeta>(200)

    fun lookupCachedTrackMeta(title: String): CachedTrackMeta? {
        if (title.isBlank()) return null
        return metaCache.get(title.trim().lowercase(Locale.US))
    }

    suspend fun triggerMood(context: Context, preset: MoodPreset): MoodLaunchResult = withContext(Dispatchers.IO) {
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

        if (useYouTubeMusic) {
            return@withContext triggerYouTubeMusicMood(context, preset)
        }
        return@withContext triggerSpotifyMood(context, preset)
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
                    val payload = JSONObject().put("ids", JSONArray().put(trackId)).toString()
                    val (code, _) = apiSend(token, "PUT", "https://api.spotify.com/v1/me/tracks", payload)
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
    /** BeatWall v25.9 — Instant Custom Mood / Keyword Search from the widget's 🔍 button (Spotify & YT Music). */
    suspend fun triggerCustomSearch(context: Context, rawQuery: String): MoodLaunchResult = withContext(Dispatchers.IO) {
        val cleanQ = rawQuery.trim()
        if (cleanQ.isBlank()) return@withContext MoodLaunchResult(false, "Enter a keyword to search")
        val queries = MoodDialMatrix.expandCustomSearchQueries(cleanQ)
        val pref = SpotifyPrefsStore.getPlayerPref(context)
        val useYtMusic = when (pref) {
            MoodPlayerPref.YT_MUSIC -> true
            MoodPlayerPref.SPOTIFY -> false
            MoodPlayerPref.AUTO -> !SpotifyPrefsStore.isConnected(context) ||
                SpotifyPrefsStore.getLastPlayerPackage(context) == PKG_YT_MUSIC
        }

        if (useYtMusic) {
            val picked = queries.shuffled().firstOrNull() ?: cleanQ
            SpotifyPrefsStore.setLastDnaLabel(context, "Search · $cleanQ")
            val playIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage(PKG_YT_MUSIC)
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Media.ENTRY_CONTENT_TYPE)
                putExtra(SearchManager.QUERY, picked)
                putExtra(Intent.EXTRA_TEXT, picked)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launched = try {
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
                MoodLaunchResult(true, "YT Music: $cleanQ", "Search · $cleanQ", 1)
            } else {
                MoodLaunchResult(false, "YouTube Music app not found")
            }
        }

        if (!SpotifyPrefsStore.isConnected(context)) {
            return@withContext MoodLaunchResult(false, "Connect Spotify inside BeatWall first")
        }
        val token = SpotifyAuthManager.getValidAccessToken(context)
            ?: return@withContext MoodLaunchResult(false, "Spotify session expired — reconnect in BeatWall")

        val localVaultIds = SpotifyPrefsStore.getServedTrackIds(context)
        val mutedArtists = SpotifyPrefsStore.getMutedArtists(context)
        val (recentIds, rawCandidates) = coroutineScope {
            val recentDef = async(Dispatchers.IO) { fetchRecentlyPlayedIds(token) }
            val searchDefs = queries.mapIndexed { idx, q ->
                async(Dispatchers.IO) {
                    val off = if (idx == 0) 0 else Random.nextInt(5)
                    val r = searchTracks(token, q, off)
                    if (r.size < 3 && off > 0) r + searchTracks(token, q, 0) else r
                }
            }
            Pair(recentDef.await(), searchDefs.awaitAll().flatten())
        }

        val lowQ = cleanQ.lowercase(Locale.US)
        val isSacredSearch = lowQ in setOf("ganesh", "ganesha", "ganpati", "shiv", "shiva", "mahadev", "jagannath", "hanuman", "ram", "krishna", "devi", "durga", "mantra", "stotram", "bhajan", "sacred", "tarini")

        val chosen = ArrayList<SpotifyTrackCandidate>(16)
        val usedIds = HashSet<String>()
        val usedArtists = HashSet<String>()
        fun collect(enforceVault: Boolean) {
            for (t in rawCandidates.shuffled()) {
                if (chosen.size >= 16) break
                if (t.id in usedIds || t.id in recentIds) continue
                if (enforceVault && t.id in localVaultIds) continue
                if (t.primaryArtistId in usedArtists) continue
                if (t.primaryArtistName.trim().lowercase(Locale.US) in mutedArtists) continue
                if (!MoodDialMatrix.isCleanTrack(t.name, t.durationMs, allowLongPieces = isSacredSearch, allowRemixes = false)) continue
                if (isSacredSearch && !MoodDialMatrix.isSacredTrackAllowed(t.name, t.primaryArtistName, t.albumName)) continue
                chosen.add(t)
                usedIds.add(t.id)
                usedArtists.add(t.primaryArtistId)
            }
        }
        collect(enforceVault = true)
        if (chosen.size < 8) collect(enforceVault = false)
        if (chosen.isEmpty()) {
            return@withContext MoodLaunchResult(false, "No matches found for '$cleanQ'")
        }

        for (t in chosen) {
            if (t.name.isNotBlank()) {
                metaCache.put(t.name.trim().lowercase(Locale.US), CachedTrackMeta(t.albumName, t.durationMs))
            }
        }
        val dnaLabel = "Search · $cleanQ"
        val (playlistId, plErr) = ensureMoodDialPlaylist(context, token, dnaLabel)
        if (playlistId.isNullOrBlank()) return@withContext MoodLaunchResult(false, "Playlist error ($plErr)")
        val (replaced, repErr) = replacePlaylistItems(token, playlistId, chosen.map { it.uri })
        if (!replaced) return@withContext MoodLaunchResult(false, "Could not queue '$cleanQ' ($repErr)")
        SpotifyPrefsStore.recordServedTrackIds(context, chosen.map { it.id })
        SpotifyPrefsStore.setLastDnaLabel(context, dnaLabel)

        val queueItems = chosen.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) }
        publishActiveQueue(context, "Up Next · $cleanQ", queueItems)
        val contextUri = "spotify:playlist:$playlistId"
        val started = wakeAndPlaySpotifyContext(context, token, contextUri, playlistId)
        if (!started) {
            return@withContext MoodLaunchResult(false, "Spotify is asleep — tap Play once or open Spotify", dnaLabel, chosen.size)
        }
        return@withContext MoodLaunchResult(true, "🔍 $cleanQ · ${chosen.size} fresh tracks", dnaLabel, chosen.size)
    }

    suspend fun triggerMoreLikeThis(context: Context): MoodLaunchResult = withContext(Dispatchers.IO) {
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
            val launched = try {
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
                add("$primaryArtist acoustic unplugged")
            }
            add("$title $primaryArtist".trim())
            if (primaryArtist.isNotBlank()) {
                add("$primaryArtist similar songs")
            }
        }.distinct()

        val mutedArtists = SpotifyPrefsStore.getMutedArtists(context) + SpotifyPrefsStore.getCooledDownArtists(context)
        val localVaultIds = SpotifyPrefsStore.getServedTrackIds(context)
        val (recentIds, rawCandidates) = coroutineScope {
            val recentDef = async(Dispatchers.IO) { fetchRecentlyPlayedIds(token) }
            val searchDefs = seedQueries.mapIndexed { idx, q ->
                async(Dispatchers.IO) {
                    val off = if (idx == 0) Random.nextInt(0, 15) else 0
                    val r = searchTracks(token, q, off)
                    if (r.size < 4 && off > 0) r + searchTracks(token, q, 0) else r
                }
            }
            Pair(recentDef.await(), searchDefs.awaitAll().flatten())
        }

        val chosen = ArrayList<SpotifyTrackCandidate>(TARGET_TRACKS_NORMAL)
        val usedTrackIds = HashSet<String>()
        val artistCounts = HashMap<String, Int>()
        val curTitleLow = title.lowercase(Locale.US)

        fun collect(enforceVault: Boolean) {
            for (t in rawCandidates.shuffled()) {
                if (chosen.size >= TARGET_TRACKS_NORMAL) break
                if (t.id in usedTrackIds) continue
                if (t.name.trim().lowercase(Locale.US) == curTitleLow) continue
                if (t.primaryArtistName.trim().lowercase(Locale.US) in mutedArtists) continue
                if (enforceVault && (t.id in recentIds || t.id in localVaultIds)) continue
                if (!MoodDialMatrix.isCleanTrack(t.name, t.durationMs, allowLongPieces = true, allowRemixes = false)) continue
                val maxPerArtist = if (primaryArtist.isNotBlank() && t.primaryArtistName.equals(primaryArtist, ignoreCase = true)) 3 else 1
                val curCnt = artistCounts[t.primaryArtistId] ?: 0
                if (curCnt >= maxPerArtist) continue
                chosen.add(t)
                usedTrackIds.add(t.id)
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
                metaCache.put(t.name.trim().lowercase(Locale.US), CachedTrackMeta(t.albumName, t.durationMs))
            }
        }
        val dnaLabel = "Radio · $shortTitle"
        val (playlistId, plErr) = ensureMoodDialPlaylist(context, token, dnaLabel)
        if (playlistId.isNullOrBlank()) {
            return@withContext MoodLaunchResult(false, "Playlist error ($plErr)")
        }
        val (replaced, repErr) = replacePlaylistItems(token, playlistId, chosen.map { it.uri })
        if (!replaced) {
            return@withContext MoodLaunchResult(false, "Could not load radio ($repErr)")
        }
        SpotifyPrefsStore.recordServedTrackIds(context, chosen.map { it.id })
        SpotifyPrefsStore.setLastDnaLabel(context, dnaLabel)

        val queueItems = chosen.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) }
        publishActiveQueue(context, "Up Next · Radio", queueItems)
        val contextUri = "spotify:playlist:$playlistId"
        val started = wakeAndPlaySpotifyContext(context, token, contextUri, playlistId)
        if (!started) {
            return@withContext MoodLaunchResult(false, "Spotify is asleep — tap Play once or open Spotify", dnaLabel, chosen.size)
        }
        return@withContext MoodLaunchResult(true, "∞ Radio: $shortTitle · ${chosen.size} tracks", dnaLabel, chosen.size)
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
        val plan = MoodDialMatrix.buildRollPlan(context, preset)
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
            val launchedWatch = try {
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

        val launched = try {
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

    private fun returnToHomeScreen(context: Context) {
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
        if (!SpotifyPrefsStore.isConnected(context)) {
            return MoodLaunchResult(
                false,
                "Open BeatWall Settings → Spotify MoodDial to connect once"
            )
        }
        val token = SpotifyAuthManager.getValidAccessToken(context)
        if (token == null) {
            if (SpotifyAuthManager.lastTokenFailureWasNetwork) {
                val cached = SpotifyPrefsStore.getCachedMoodQueue(context, preset.id)
                val savedPlId = SpotifyPrefsStore.getPlaylistId(context)
                val fallbackUri = cached.firstOrNull()?.first?.takeIf { it.isNotBlank() }
                    ?: savedPlId.takeIf { it.isNotBlank() }?.let { "spotify:playlist:$it" }
                if (!fallbackUri.isNullOrBlank()) {
                    if (cached.isNotEmpty()) {
                        publishActiveQueue(
                            context,
                            "Cached · ${preset.shortLabel}",
                            cached.map { QueueTrackItem(it.first, it.second, it.third) }
                        )
                    }
                    val woke = wakeSpotifyViaMediaBrowser(context, fallbackUri, null) ||
                        sendTargetedMediaPlayButton(context, PKG_SPOTIFY)
                    if (woke) {
                        return MoodLaunchResult(true, "Offline Cache · ${preset.shortLabel}", preset.shortLabel, cached.size)
                    }
                }
                return MoodLaunchResult(false, "Weak mobile signal — tap again to roll")
            }
            return MoodLaunchResult(false, "Spotify session expired — reconnect once in BeatWall Settings")
        }

        val plan = MoodDialMatrix.buildRollPlan(context, preset)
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

        // Step 1: Fetch exclusion lists + cached 250-track Liked Library + 6 parallel 9-Axis Search queries
        val (recentIds, likedTracks, rawCandidates) = coroutineScope {
            val recentDef = async(Dispatchers.IO) { fetchRecentlyPlayedIds(token) }
            val likedDef = async(Dispatchers.IO) { fetchLikedTracksCached(context, token) }
            val searchDefs = plan.queries.map { spec ->
                async(Dispatchers.IO) {
                    val primary = searchTracks(token, spec.query, spec.offset)
                    if (primary.size < 3 && spec.offset > 0) {
                        primary + searchTracks(token, spec.query, 0)
                    } else {
                        primary
                    }
                }
            }
            val rec = recentDef.await()
            val liked = likedDef.await()
            val found = searchDefs.awaitAll().flatten()
            Triple(rec, liked, found)
        }

        val likedIds = likedTracks.map { it.id }.toSet()
        val hardExclude = HashSet<String>(recentIds.size + localVaultIds.size + likedIds.size)
        hardExclude.addAll(recentIds)
        hardExclude.addAll(localVaultIds)
        if (pureExplorer) {
            hardExclude.addAll(likedIds)
        }

        // Step 2: BeatWall v26.0 — 3-Tier Mixed-Bag Engine (40% Iconic Jewels / 35% Fresh Modern / 25% Unexplored Gems)
        // + Genre-Matched Favorites + Zero-Junk + Max 1 Track Per Artist
        val usedTrackIds = HashSet<String>()
        val artistUseCounts = HashMap<String, Int>()
        val maxPerArtist = when (preset) {
            MoodPreset.SAMBALPURI, MoodPreset.ODIA, MoodPreset.SACRED, MoodPreset.SHAKTI_TANDAV, MoodPreset.CLASSICAL -> 3
            MoodPreset.SOUTH_FOLK, MoodPreset.MONSOON_DRIVE -> 2
            else -> 1
        }

        fun isEligible(t: SpotifyTrackCandidate, enforceLocalVault: Boolean): Boolean {
            if (t.id in usedTrackIds) return false
            if ((artistUseCounts[t.primaryArtistId] ?: 0) >= maxPerArtist) return false
            if (t.primaryArtistName.trim().lowercase(Locale.US) in mutedArtists) return false
            if (t.id in recentIds) return false
            if (enforceLocalVault && t.id in hardExclude) return false
            if (!MoodDialMatrix.isCleanTrack(t.name, t.durationMs, plan.allowLongPieces, plan.allowRemixes)) return false
            if (!MoodDialMatrix.isTrackAllowedForPreset(preset, t.name, t.primaryArtistName, t.albumName)) return false
            return true
        }

        fun rankCandidates(list: List<SpotifyTrackCandidate>): List<SpotifyTrackCandidate> {
            return list.sortedByDescending { cand: SpotifyTrackCandidate ->
                val aKey = cand.primaryArtistName.trim().lowercase(Locale.US)
                val loveWeight: Int = lovedArtists[aKey] ?: 0
                Random.nextFloat() + (loveWeight.toFloat() * 0.16f)
            }
        }

        val jewelsPool = ArrayList<SpotifyTrackCandidate>()
        val freshPool = ArrayList<SpotifyTrackCandidate>()
        val gemsPool = ArrayList<SpotifyTrackCandidate>()
        val favPool = ArrayList<SpotifyTrackCandidate>()

        val targetJewels = maxOf(4, (targetCount * 40) / 100)
        val targetFresh = maxOf(4, (targetCount * 35) / 100)
        val targetGems = maxOf(3, targetCount - targetJewels - targetFresh)

        // 2a. Genre-matched personal favorites (strictly purity-checked via doesTrackMatchMood)
        if (!pureExplorer && likedTracks.isNotEmpty()) {
            val matchedFavs = likedTracks.filter { fg ->
                fg.id !in recentIds &&
                    !SpotifyPrefsStore.isTrackBanned(context, fg.name, fg.primaryArtistName) &&
                    fg.primaryArtistName.trim().lowercase(Locale.US) !in mutedArtists &&
                    MoodDialMatrix.isCleanTrack(fg.name, fg.durationMs, plan.allowLongPieces, plan.allowRemixes) &&
                    MoodDialMatrix.doesTrackMatchMood(preset, fg.name, fg.primaryArtistName, fg.albumName)
            }.shuffled().take(3)
            for (fg in matchedFavs) {
                if (fg.id !in usedTrackIds && (artistUseCounts[fg.primaryArtistId] ?: 0) < maxPerArtist) {
                    favPool.add(fg)
                    usedTrackIds.add(fg.id)
                    artistUseCounts[fg.primaryArtistId] = (artistUseCounts[fg.primaryArtistId] ?: 0) + 1
                }
            }
        }

        // 2b. BeatWall v26.3 — Relative-Percentile 3-Tier Partitioning (never favors English pop over regional hits!)
        val validCandidates = rawCandidates.filter {
            !SpotifyPrefsStore.isTrackBanned(context, it.name, it.primaryArtistName) &&
                MoodDialMatrix.isTrackAllowedForPreset(preset, it.name, it.primaryArtistName, it.albumName)
        }
        val popsSorted = validCandidates.map { it.popularity }.sorted()
        val jewelFloor = if (popsSorted.size >= 5) popsSorted[(popsSorted.size * 60) / 100] else 35
        val freshFloor = if (popsSorted.size >= 5) popsSorted[(popsSorted.size * 25) / 100] else 18

        val rankedAll = rankCandidates(validCandidates)
        fun fillTiers(enforceLocalVault: Boolean) {
            for (t in rankedAll) {
                if (jewelsPool.size + freshPool.size + gemsPool.size + favPool.size >= targetCount) break
                if (!isEligible(t, enforceLocalVault)) continue
                when {
                    t.popularity >= jewelFloor && jewelsPool.size < targetJewels -> {
                        jewelsPool.add(t)
                        usedTrackIds.add(t.id)
                        artistUseCounts[t.primaryArtistId] = (artistUseCounts[t.primaryArtistId] ?: 0) + 1
                    }
                    t.popularity >= freshFloor && freshPool.size < targetFresh -> {
                        freshPool.add(t)
                        usedTrackIds.add(t.id)
                        artistUseCounts[t.primaryArtistId] = (artistUseCounts[t.primaryArtistId] ?: 0) + 1
                    }
                    gemsPool.size < targetGems -> {
                        gemsPool.add(t)
                        usedTrackIds.add(t.id)
                        artistUseCounts[t.primaryArtistId] = (artistUseCounts[t.primaryArtistId] ?: 0) + 1
                    }
                }
            }
            // Top-up any remaining slots from eligible candidates regardless of popularity bucket
            for (t in rankedAll) {
                if (jewelsPool.size + freshPool.size + gemsPool.size + favPool.size >= targetCount) break
                if (!isEligible(t, enforceLocalVault)) continue
                when {
                    jewelsPool.size < targetJewels -> jewelsPool.add(t)
                    freshPool.size < targetFresh -> freshPool.add(t)
                    else -> gemsPool.add(t)
                }
                usedTrackIds.add(t.id)
                artistUseCounts[t.primaryArtistId] = (artistUseCounts[t.primaryArtistId] ?: 0) + 1
            }
        }

        fillTiers(enforceLocalVault = true)
        if (jewelsPool.size + freshPool.size + gemsPool.size + favPool.size < minOf(targetCount, 10)) {
            fillTiers(enforceLocalVault = false)
        }

        // Step 3: BeatWall v26.0 — DJ-Grade Hook-First Sequencing
        // Always open with an Iconic Jewel (or matched Favorite), then weave Fresh -> Jewel -> Gem -> Fresh
        val chosen = ArrayList<SpotifyTrackCandidate>(targetCount)
        val qJewels = ArrayDeque(jewelsPool.sortedByDescending { it.popularity })
        val qFresh = ArrayDeque(freshPool.shuffled())
        val qGems = ArrayDeque(gemsPool.shuffled())
        val qFavs = ArrayDeque(favPool.shuffled())

        // Track 1: Guaranteed Hook (highest-energy/affinity Jewel or Favorite)
        if (qJewels.isNotEmpty()) chosen.add(qJewels.removeFirst())
        else if (qFavs.isNotEmpty()) chosen.add(qFavs.removeFirst())

        while (chosen.size < targetCount && (qJewels.isNotEmpty() || qFresh.isNotEmpty() || qGems.isNotEmpty() || qFavs.isNotEmpty())) {
            if (qFresh.isNotEmpty() && chosen.size < targetCount) chosen.add(qFresh.removeFirst())
            if (qJewels.isNotEmpty() && chosen.size < targetCount) chosen.add(qJewels.removeFirst())
            if (qGems.isNotEmpty() && chosen.size < targetCount) chosen.add(qGems.removeFirst())
            if (qFavs.isNotEmpty() && chosen.size < targetCount) chosen.add(qFavs.removeFirst())
            if (qFresh.isNotEmpty() && chosen.size < targetCount) chosen.add(qFresh.removeFirst())
        }

        if (chosen.isEmpty()) {
            val cached = SpotifyPrefsStore.getCachedMoodQueue(context, preset.id)
            if (cached.isNotEmpty()) {
                val cachedItems = cached.map { QueueTrackItem(it.first, it.second, it.third) }
                val savedPlId = SpotifyPrefsStore.getPlaylistId(context)
                if (savedPlId.isNotBlank()) {
                    val rotated = if (cachedItems.size > 2) listOf(cachedItems.first()) + cachedItems.drop(1).shuffled() else cachedItems
                    val (repOk, _) = replacePlaylistItems(token, savedPlId, rotated.map { it.uri })
                    publishActiveQueue(context, "Up Next · ${preset.shortLabel}", rotated)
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
                metaCache.put(t.name.trim().lowercase(Locale.US), CachedTrackMeta(t.albumName, t.durationMs))
            }
        }

        val ordered = chosen

        // Step 4: Reuse or create single private "BeatWall MoodDial" playlist using 2026 /me/playlists endpoint
        val (playlistId, plErr) = ensureMoodDialPlaylist(context, token, plan.dnaSummary)
        if (playlistId.isNullOrBlank()) {
            return MoodLaunchResult(false, "Playlist error ($plErr) — tap Test Connection once")
        }

        val (replaced, repErr) = replacePlaylistItems(token, playlistId, ordered.map { it.uri })
        if (!replaced) {
            return MoodLaunchResult(false, "Could not load tracks ($repErr) — check Spotify Premium")
        }

        SpotifyPrefsStore.recordServedTrackIds(context, ordered.map { it.id })
        val queueItems = ordered.map { QueueTrackItem(it.uri, it.name, it.primaryArtistName) }
        SpotifyPrefsStore.saveCachedMoodQueue(context, preset.id, queueItems.map { Triple(it.uri, it.title, it.artist) })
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

        return MoodLaunchResult(
            success = true,
            message = "${ordered.size} fresh tracks · ${plan.dnaSummary}$sleepNote",
            dnaSummary = plan.dnaSummary,
            trackCount = ordered.size
        )
    }

    private fun fetchRecentlyPlayedIds(token: String): Set<String> {
        val out = HashSet<String>()
        val body = apiGet(token, "https://api.spotify.com/v1/me/player/recently-played?limit=50") ?: return out
        try {
            val items = JSONObject(body).optJSONArray("items") ?: return out
            for (i in 0 until items.length()) {
                val id = items.optJSONObject(i)?.optJSONObject("track")?.optString("id", "").orEmpty()
                if (id.isNotBlank()) out.add(id)
            }
        } catch (_: Throwable) {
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

    private fun ensureMoodDialPlaylist(context: Context, token: String, dnaSummary: String): Pair<String?, String> {
        val savedId = SpotifyPrefsStore.getPlaylistId(context)
        if (savedId.isNotBlank()) {
            val descBody = JSONObject()
                .put("description", "BeatWall 9-Axis MoodDial · $dnaSummary")
                .toString()
            val (code, _) = apiSend(token, "PUT", "https://api.spotify.com/v1/playlists/$savedId", descBody)
            if (code in 200..299) return Pair(savedId, "OK")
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
        if (playlistId.isNotBlank()) {
            return@withContext wakeAndPlaySpotifyContext(
                context = context,
                token = token,
                contextUri = "spotify:playlist:$playlistId",
                playlistId = playlistId,
                offsetIndex = index
            )
        }
        val phoneId = findSmartphoneDeviceId(token) ?: return@withContext false
        val encId = try { URLEncoder.encode(phoneId, "UTF-8") } catch (_: Exception) { phoneId }
        val payload = JSONObject().put("uris", JSONArray().put(items[index].uri)).toString()
        val (code, _) = apiSend(token, "PUT", "https://api.spotify.com/v1/me/player/play?device_id=$encId", payload)
        code in 200..299
    }

    /** BeatWall v26.5 — Endless Highway Auto-Refill: silently appends 12 fresh purity-gated tracks near queue end. */
    fun onTrackChangedCheckAutoRefill(context: Context, title: String, artist: String, packageName: String) {
        if (packageName != PKG_SPOTIFY || title.isBlank()) return
        if (SleepFadeController.getRemainingMinutes(context) > 0) return
        val now = System.currentTimeMillis()
        if (now - lastAutoRefillMs < AUTO_REFILL_COOLDOWN_MS) return
        val (_, currentQueue) = getActiveQueueSnapshot(context)
        if (currentQueue.size < 6) return
        val lowTitle = title.trim().lowercase(Locale.US)
        val matchIdx = currentQueue.indexOfLast { it.title.trim().lowercase(Locale.US) == lowTitle }
        if (matchIdx < 0 || matchIdx < currentQueue.size - 3) return
        if (!isAutoRefilling.compareAndSet(false, true)) return

        val appCtx = context.applicationContext
        appIoScope.launch {
            try {
                val activeMoodId = SpotifyPrefsStore.getActiveMoodId(appCtx)
                val preset = MoodPreset.fromId(activeMoodId)
                val token = SpotifyAuthManager.getValidAccessToken(appCtx) ?: return@launch
                val playlistId = SpotifyPrefsStore.getPlaylistId(appCtx)
                if (playlistId.isBlank()) return@launch

                val plan = MoodDialMatrix.buildRollPlan(appCtx, preset)
                val existingUris = currentQueue.map { it.uri }.toHashSet()
                val servedVault = SpotifyPrefsStore.getServedTrackIds(appCtx)
                val mutedArtists = SpotifyPrefsStore.getMutedArtists(appCtx)
                val cooldownArtists = SpotifyPrefsStore.getCooledDownArtists(appCtx)
                val maxPerArtist = if (preset in setOf(MoodPreset.SAMBALPURI, MoodPreset.ODIA, MoodPreset.SOUTH_FOLK, MoodPreset.SACRED, MoodPreset.SHAKTI_TANDAV)) 3 else 2

                val seeds = plan.queries.shuffled().take(4)
                val raw: List<SpotifyTrackCandidate> = coroutineScope {
                    seeds.map { spec ->
                        async(Dispatchers.IO) {
                            searchTracks(token, spec.query, spec.offset)
                        }
                    }.awaitAll().flatten()
                }
                val added = ArrayList<SpotifyTrackCandidate>()
                val usedArtists = HashMap<String, Int>()
                for (t in raw.shuffled()) {
                    if (added.size >= AUTO_REFILL_COUNT) break
                    if (t.uri in existingUris || t.id in servedVault) continue
                    val aLow = t.primaryArtistName.trim().lowercase(Locale.US)
                    if (aLow in mutedArtists || aLow in cooldownArtists) continue
                    if (SpotifyPrefsStore.isTrackBanned(appCtx, t.name, t.primaryArtistName)) continue
                    if (!MoodDialMatrix.isCleanTrack(t.name, t.durationMs, plan.allowLongPieces, plan.allowRemixes)) continue
                    if (!MoodDialMatrix.isTrackAllowedForPreset(preset, t.name, t.primaryArtistName, t.albumName)) continue
                    if ((usedArtists[t.primaryArtistId] ?: 0) >= maxPerArtist) continue
                    added.add(t)
                    existingUris.add(t.uri)
                    usedArtists[t.primaryArtistId] = (usedArtists[t.primaryArtistId] ?: 0) + 1
                }
                if (added.isNotEmpty()) {
                    val (ok, _) = appendPlaylistItems(token, playlistId, added.map { it.uri })
                    if (ok) {
                        lastAutoRefillMs = System.currentTimeMillis()
                        SpotifyPrefsStore.recordServedTrackIds(appCtx, added.map { it.id })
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

        // Feb 2026 Spotify Web API: PUT /v1/playlists/{id}/items (replaces /tracks for Dev Mode apps)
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

    private fun tryStartPlaybackWithDeviceDiscovery(
        token: String,
        contextUri: String,
        offsetIndex: Int? = null
    ): Boolean {
        // Strictly target this Smartphone ONLY — never call bare /me/player/play which can hijack Echo/Alexa!
        val phoneId = findSmartphoneDeviceId(token) ?: return false
        val encId = try { URLEncoder.encode(phoneId, "UTF-8") } catch (_: Exception) { phoneId }
        val json = JSONObject().put("context_uri", contextUri)
        if (offsetIndex != null && offsetIndex >= 0) {
            json.put("offset", JSONObject().put("position", offsetIndex))
        }
        val (devCode, _) = apiSend(
            token,
            "PUT",
            "https://api.spotify.com/v1/me/player/play?device_id=$encId",
            json.toString()
        )
        if (devCode in 200..299) {
            if (offsetIndex == null) {
                enforceLinearPlaybackModes(token, phoneId)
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
    private suspend fun wakeAndPlaySpotifyContext(
        context: Context,
        token: String,
        contextUri: String,
        playlistId: String,
        offsetIndex: Int? = null
    ): Boolean {
        // 1. Instant Spotify Connect (works immediately whenever Spotify is warm)
        if (tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)) return true

        // 2. Active MediaController background wake (zero UI)
        val spCtrl = findActiveControllerForPackage(context, PKG_SPOTIFY)
        if (spCtrl != null) {
            try {
                if (offsetIndex == null) {
                    spCtrl.transportControls.playFromUri(Uri.parse(contextUri), null)
                } else {
                    spCtrl.transportControls.play()
                }
                delay(1000L)
                if (tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)) return true
                val st = findActiveControllerForPackage(context, PKG_SPOTIFY)?.playbackState?.state
                if (offsetIndex == null && (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING)) {
                    return true
                }
                spCtrl.transportControls.play()
                delay(900L)
                if (tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)) return true
            } catch (_: Throwable) {
            }
        }

        // 3. Android 14/15 BAL-Bypass: Bind directly to Spotify's MediaBrowserService to cold-boot its audio engine!
        val wokeViaBrowser = wakeSpotifyViaMediaBrowser(context, contextUri, offsetIndex)
        if (wokeViaBrowser) {
            for (attempt in 0 until 4) {
                delay(if (attempt == 0) 700L else 800L)
                if (tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)) return true
            }
            val st = findActiveControllerForPackage(context, PKG_SPOTIFY)?.playbackState?.state
            if (offsetIndex == null && (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING)) {
                return true
            }
        }

        // 4. Secondary BAL-Bypass: Targeted ACTION_MEDIA_BUTTON (KEYCODE_MEDIA_PLAY) to Spotify's receiver
        if (sendTargetedMediaPlayButton(context, PKG_SPOTIFY)) {
            for (attempt in 0 until 3) {
                delay(if (attempt == 0) 1100L else 900L)
                if (tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)) return true
            }
        }

        // 5. Last-resort Activity launch (works when phone is unlocked) + auto-return Home
        val wokeViaSearch = launchSpotifyAutoPlayIntent(context)
        if (!wokeViaSearch) {
            launchSpotifyPlaylist(context, playlistId)
        }
        delay(1500L)
        var lockedIn = tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)
        if (!lockedIn) {
            delay(1200L)
            lockedIn = tryStartPlaybackWithDeviceDiscovery(token, contextUri, offsetIndex)
        }
        val stFinal = findActiveControllerForPackage(context, PKG_SPOTIFY)?.playbackState?.state
        val playingNow = lockedIn || (offsetIndex == null && (stFinal == PlaybackState.STATE_PLAYING || stFinal == PlaybackState.STATE_BUFFERING))
        if (playingNow) {
            returnToHomeScreen(context)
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

        val ok = withTimeoutOrNull(3500L) { done.await() } ?: false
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

    private fun findSmartphoneDeviceId(token: String): String? {
        val body = apiGet(token, "https://api.spotify.com/v1/me/player/devices") ?: return null
        return try {
            val devices = JSONObject(body).optJSONArray("devices") ?: return null
            var activePhoneId: String? = null
            var anyPhoneId: String? = null
            for (i in 0 until devices.length()) {
                val d = devices.optJSONObject(i) ?: continue
                if (d.optBoolean("is_restricted", false)) continue
                val id = d.optString("id", "")
                if (id.isBlank()) continue
                val type = d.optString("type", "")
                val name = d.optString("name", "").lowercase(Locale.US)
                // Explicitly reject Echo / Alexa / smart speakers / TVs / computers
                if (name.contains("echo") || name.contains("alexa") ||
                    type.equals("Speaker", ignoreCase = true) ||
                    type.equals("CastAudio", ignoreCase = true) ||
                    type.equals("TV", ignoreCase = true) ||
                    type.equals("Computer", ignoreCase = true)
                ) continue

                val isPhone = type.equals("Smartphone", ignoreCase = true) ||
                    type.equals("Automobile", ignoreCase = true) ||
                    name.contains("galaxy") || name.contains("samsung") || name.contains("s23")
                if (isPhone) {
                    if (d.optBoolean("is_active", false)) activePhoneId = id
                    if (anyPhoneId == null) anyPhoneId = id
                }
            }
            activePhoneId ?: anyPhoneId
        } catch (_: Throwable) {
            null
        }
    }

    private fun launchSpotifyAutoPlayIntent(context: Context): Boolean {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            setPackage(PKG_SPOTIFY)
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE)
            putExtra(MediaStore.EXTRA_MEDIA_PLAYLIST, PLAYLIST_NAME)
            putExtra(SearchManager.QUERY, PLAYLIST_NAME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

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
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4000
            readTimeout = 4000
            setRequestProperty("Authorization", "Bearer $token")
        }
        return try {
            if (conn.responseCode == 200) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun apiSend(token: String, method: String, urlStr: String, jsonBody: String): Pair<Int, String?> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            doOutput = true
            connectTimeout = 4500
            readTimeout = 4500
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
        }
        return try {
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }
            Pair(code, body)
        } catch (_: Throwable) {
            Pair(-1, null)
        } finally {
            conn.disconnect()
        }
    }
}
