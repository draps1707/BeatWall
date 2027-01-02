package com.beatwall.lyrics.spotify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class MoodPlayerPref(val id: Int) {
    AUTO(0),
    SPOTIFY(1),
    YT_MUSIC(2);

    companion object {
        fun fromId(id: Int): MoodPlayerPref = values().firstOrNull { it.id == id } ?: AUTO
    }
}

object SpotifyPrefsStore {
    private const val PREFS = "beatwall_spotify_mooddial"
    private const val KEY_CLIENT_ID = "client_id"
    private const val KEY_ACCESS_TOKEN = "access_token"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_EXPIRES_AT = "expires_at_ms"
    private const val KEY_USER_ID = "user_id"
    private const val KEY_DISPLAY_NAME = "display_name"
    private const val KEY_PLAYLIST_ID = "playlist_id"
    private const val KEY_CODE_VERIFIER = "pkce_code_verifier"
    private const val KEY_OAUTH_STATE = "pkce_oauth_state"
    private const val KEY_PURE_EXPLORER = "pure_explorer_mode"
    private const val KEY_PLAYER_PREF = "mood_player_pref"
    private const val KEY_LAST_PLAYER_PKG = "last_player_pkg"
    private const val KEY_LAST_DNA = "last_dna_label"
    private const val KEY_ACTIVE_MOOD_ID = "active_mood_id"
    private const val KEY_NOW_PLAYING_TITLE = "now_playing_title"
    private const val KEY_NOW_PLAYING_ARTIST = "now_playing_artist"
    private const val KEY_NOW_PLAYING_ACTIVE = "now_playing_active"
    private const val KEY_NOW_PLAYING_ACCENT = "now_playing_accent"
    private const val KEY_COOLDOWN_ARTISTS = "cooldown_artists_30d_v1"
    private const val KEY_LOVED_TRACKS = "loved_tracks_v1"
    private const val KEY_LOVED_ARTISTS = "loved_artists_boost_v1"
    private const val KEY_SLEEP_END_MS = "sleep_fade_end_ms_v1"
    private const val KEY_AUDIO_ROUTE = "audio_route_ctx_v1"
    private const val KEY_AUDIO_ROUTE_TS = "audio_route_ts_v1"
    private const val KEY_LIKED_CACHE_JSON = "liked_tracks_cache_v1"
    private const val KEY_LIKED_CACHE_TS = "liked_tracks_cache_ts_v1"
    private const val LIKED_CACHE_TTL_MS = 12L * 60L * 60L * 1000L
    private const val THIRTY_DAYS_MS = 30L * 24L * 60L * 60L * 1000L
    private const val ROUTE_TTL_MS = 3L * 60L * 60L * 1000L
    private const val MAX_LOVED_TRACKS = 500
    private const val MAX_LOVED_ARTISTS = 120
    private const val KEY_BT_DEVICES = "bt_autoplay_devices"
    private const val KEY_BT_LAST_TRIGGER = "bt_last_trigger_ms"
    private const val KEY_AA_AUTO_PLAY = "android_auto_auto_play_enabled"
    private const val KEY_AA_LAST_TRIGGER = "android_auto_last_trigger_ms"
    private const val KEY_AA_REVERSE_RESUME = "android_auto_reverse_resume_enabled"
    private const val KEY_RECENT_OPENERS = "recent_opener_track_ids_v1"
    private const val KEY_LAST_PLAYING_SLOT_ID = "last_playing_micro_slot_id"
    private const val KEY_LAST_PLAYING_SLOT_TS = "last_playing_micro_slot_ts"
    private const val KEY_MUTED_ARTISTS = "muted_artists_v1"
    private const val KEY_SERVED_VAULT = "served_track_vault_v1"
    private const val KEY_SERVED_VAULT_MIGRATED_V31 = "served_vault_migrated_v31"
    private const val KEY_YT_SEED_VAULT = "served_yt_seeds_v1"
    private const val KEY_YT_VIDEO_VAULT = "served_yt_videos_v1"
    private const val KEY_AI_DJ_ENABLED = "ai_dj_enabled_v1"
    private const val KEY_GEMINI_API_KEY = "ai_gemini_api_key_v1"
    private const val KEY_GEMINI_MODEL_ID = "ai_gemini_model_id_v1"
    private const val KEY_GEMINI_MODEL_MIGRATED_V3154 = "ai_gemini_model_migrated_v3154"
    private const val KEY_GROQ_API_KEY = "ai_groq_api_key_v1"
    private const val KEY_GROQ_MODEL_ID = "ai_groq_model_id_v1"
    const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite"
    const val DEFAULT_GROQ_MODEL = "openai/gpt-oss-20b"
    private const val KEY_LAST_AI_CURATE_REASON = "last_ai_curate_reason_v1"
    private const val KEY_LAST_AI_CURATE_PRESET = "last_ai_curate_preset_v1"
    private const val KEY_CUSTOM_VIBE_QUERY = "custom_vibe_query_v1"
    private const val KEY_SPOTIFY_QUOTA_UNTIL_MS = "spotify_quota_until_ms_v1"

    private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
    private const val THREE_DAYS_MS = 3L * 24L * 60L * 60L * 1000L
    private const val MAX_VAULT_ENTRIES = 1200
    private const val MAX_YT_SEEDS = 40
    private const val MAX_YT_VIDEOS = 120
    private const val KEY_RECENT_SEARCHES = "recent_custom_searches_v1"
    private const val KEY_MOOD_ARTISTS = "mood_loved_artists_v2"
    private const val KEY_BANNED_TRACKS = "banned_tracks_v1"
    private const val KEY_CACHED_MOOD_QUEUES = "cached_mood_queues_v1"
    private const val KEY_ACTIVE_QUEUE_JSON = "active_queue_json_v1"
    private const val KEY_CAR_DEFAULT_MOOD = "car_default_mood_v1"
    private const val KEY_BUDS_DEFAULT_MOOD = "buds_default_mood_v1"
    private const val KEY_SLEEP_DEFAULT_MIN = "sleep_default_min_v1"
    private const val SIXTY_DAYS_MS = 60L * 24L * 60L * 60L * 1000L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getClientId(context: Context): String =
        prefs(context).getString(KEY_CLIENT_ID, "").orEmpty().trim()

    fun setClientId(context: Context, clientId: String) {
        prefs(context).edit().putString(KEY_CLIENT_ID, clientId.trim()).apply()
    }

    fun getAccessToken(context: Context): String =
        prefs(context).getString(KEY_ACCESS_TOKEN, "").orEmpty()

    fun getRefreshToken(context: Context): String =
        prefs(context).getString(KEY_REFRESH_TOKEN, "").orEmpty()

    fun getExpiresAtMs(context: Context): Long =
        prefs(context).getLong(KEY_EXPIRES_AT, 0L)

    fun saveTokens(context: Context, accessToken: String, refreshToken: String?, expiresInSec: Long) {
        val ed = prefs(context).edit()
            .putString(KEY_ACCESS_TOKEN, accessToken)
            .putLong(KEY_EXPIRES_AT, System.currentTimeMillis() + (expiresInSec.coerceAtLeast(60L) * 1000L))
        if (!refreshToken.isNullOrBlank()) {
            ed.putString(KEY_REFRESH_TOKEN, refreshToken)
        }
        ed.apply()
    }

    fun clearAuth(context: Context) {
        prefs(context).edit()
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .remove(KEY_EXPIRES_AT)
            .remove(KEY_USER_ID)
            .remove(KEY_DISPLAY_NAME)
            .remove(KEY_PLAYLIST_ID)
            .apply()
    }

    fun isConnected(context: Context): Boolean =
        getClientId(context).isNotBlank() &&
            (getRefreshToken(context).isNotBlank() || getAccessToken(context).isNotBlank())

    fun getUserId(context: Context): String =
        prefs(context).getString(KEY_USER_ID, "").orEmpty()

    fun getDisplayName(context: Context): String =
        prefs(context).getString(KEY_DISPLAY_NAME, "").orEmpty()

    fun saveUserProfile(context: Context, userId: String, displayName: String) {
        prefs(context).edit()
            .putString(KEY_USER_ID, userId)
            .putString(KEY_DISPLAY_NAME, displayName.ifBlank { userId })
            .apply()
    }

    fun getPlaylistId(context: Context): String =
        prefs(context).getString(KEY_PLAYLIST_ID, "").orEmpty()

    fun setPlaylistId(context: Context, playlistId: String) {
        prefs(context).edit().putString(KEY_PLAYLIST_ID, playlistId).apply()
    }

    fun getCodeVerifier(context: Context): String =
        prefs(context).getString(KEY_CODE_VERIFIER, "").orEmpty()

    fun setCodeVerifier(context: Context, verifier: String) {
        prefs(context).edit().putString(KEY_CODE_VERIFIER, verifier).apply()
    }

    fun getOAuthState(context: Context): String =
        prefs(context).getString(KEY_OAUTH_STATE, "").orEmpty()

    fun setOAuthState(context: Context, state: String) {
        prefs(context).edit().putString(KEY_OAUTH_STATE, state).apply()
    }

    fun clearPkceTransient(context: Context) {
        prefs(context).edit().remove(KEY_CODE_VERIFIER).remove(KEY_OAUTH_STATE).apply()
    }

    fun isPureExplorer(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PURE_EXPLORER, true)

    fun setPureExplorer(context: Context, pure: Boolean) {
        prefs(context).edit().putBoolean(KEY_PURE_EXPLORER, pure).apply()
    }

    fun getPlayerPref(context: Context): MoodPlayerPref =
        MoodPlayerPref.fromId(prefs(context).getInt(KEY_PLAYER_PREF, MoodPlayerPref.AUTO.id))

    fun setPlayerPref(context: Context, pref: MoodPlayerPref) {
        prefs(context).edit().putInt(KEY_PLAYER_PREF, pref.id).apply()
    }

    fun getLastPlayerPackage(context: Context): String =
        prefs(context).getString(KEY_LAST_PLAYER_PKG, "").orEmpty()

    fun setLastPlayerPackage(context: Context, pkg: String) {
        if (pkg == "com.spotify.music" || pkg == "com.google.android.apps.youtube.music") {
            prefs(context).edit().putString(KEY_LAST_PLAYER_PKG, pkg).apply()
        }
    }

    fun getLastDnaLabel(context: Context): String =
        prefs(context).getString(KEY_LAST_DNA, "").orEmpty()

    fun setLastDnaLabel(context: Context, label: String) {
        prefs(context).edit().putString(KEY_LAST_DNA, label).apply()
    }

    fun getActiveMoodId(context: Context): String =
        prefs(context).getString(KEY_ACTIVE_MOOD_ID, MoodPreset.AUTO_PILOT.id).orEmpty()

    fun setActiveMoodId(context: Context, moodId: String) {
        prefs(context).edit().putString(KEY_ACTIVE_MOOD_ID, moodId).apply()
    }

    fun setNowPlayingWidgetInfo(
        context: Context,
        title: String,
        isPlaying: Boolean,
        accentColor: Int = 0,
        artist: String = ""
    ) {
        prefs(context).edit()
            .putString(KEY_NOW_PLAYING_TITLE, title.trim())
            .putString(KEY_NOW_PLAYING_ARTIST, artist.trim())
            .putBoolean(KEY_NOW_PLAYING_ACTIVE, isPlaying)
            .putInt(KEY_NOW_PLAYING_ACCENT, if (isPlaying) accentColor else 0)
            .apply()
    }

    fun getNowPlayingWidgetTitle(context: Context): String? {
        val p = prefs(context)
        if (!p.getBoolean(KEY_NOW_PLAYING_ACTIVE, false)) return null
        val t = p.getString(KEY_NOW_PLAYING_TITLE, "").orEmpty().trim()
        return t.ifBlank { null }
    }

    fun getNowPlayingWidgetArtist(context: Context): String {
        return prefs(context).getString(KEY_NOW_PLAYING_ARTIST, "").orEmpty().trim()
    }

    fun getNowPlayingWidgetAccent(context: Context): Int {
        val p = prefs(context)
        if (!p.getBoolean(KEY_NOW_PLAYING_ACTIVE, false)) return 0
        return p.getInt(KEY_NOW_PLAYING_ACCENT, 0)
    }

    fun getSleepTimerEndMs(context: Context): Long =
        prefs(context).getLong(KEY_SLEEP_END_MS, 0L)

    fun setSleepTimerEndMs(context: Context, endMs: Long) {
        prefs(context).edit().putLong(KEY_SLEEP_END_MS, endMs.coerceAtLeast(0L)).apply()
    }

    private fun normalizeArtistPrimary(artistName: String): String =
        artistName.split(",", "&", "feat.", "ft.", "|")
            .firstOrNull().orEmpty().trim().lowercase(Locale.US)

    private fun makeLovedTrackKey(title: String, artist: String): String =
        "${title.trim().lowercase(Locale.US)}|${normalizeArtistPrimary(artist)}"

    private val jsonCacheLock = Any()
    private var lovedTracksCache: LinkedHashSet<String>? = null
    private var bannedTracksCache: HashMap<String, Long>? = null
    private var servedTrackCache: LinkedHashMap<String, Long>? = null
    private var cachedMoodQueuesCache: HashMap<String, List<Triple<String, String, String>>>? = null

    private fun loadLovedTracksLocked(context: Context): LinkedHashSet<String> {
        lovedTracksCache?.let { return it }
        val set = LinkedHashSet<String>()
        val raw = prefs(context).getString(KEY_LOVED_TRACKS, null)
        if (!raw.isNullOrBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "")
                    if (s.isNotBlank()) set.add(s)
                }
            } catch (_: Throwable) {}
        }
        lovedTracksCache = set
        return set
    }

    fun isTrackLoved(context: Context, title: String, artist: String): Boolean {
        if (title.isBlank()) return false
        val key = makeLovedTrackKey(title, artist)
        return synchronized(jsonCacheLock) {
            loadLovedTracksLocked(context).contains(key)
        }
    }

    fun recordLovedTrack(context: Context, title: String, artist: String, boostWeight: Int = 2) {
        if (title.isBlank()) return
        val key = makeLovedTrackKey(title, artist)
        synchronized(jsonCacheLock) {
            val set = loadLovedTracksLocked(context)
            set.remove(key)
            set.add(key)
            while (set.size > MAX_LOVED_TRACKS) {
                val it = set.iterator()
                if (it.hasNext()) { it.next(); it.remove() } else break
            }
            val outArr = JSONArray()
            for (s in set) outArr.put(s)
            prefs(context).edit().putString(KEY_LOVED_TRACKS, outArr.toString()).apply()
        }

        if (artist.isNotBlank()) {
            boostLovedArtist(context, artist, boostWeight)
        }
    }

    fun recordFullListenArtist(context: Context, artistName: String) {
        if (artistName.isBlank()) return
        boostLovedArtist(context, artistName, 1)
    }

    private fun boostLovedArtist(context: Context, artistName: String, delta: Int) {
        val primary = normalizeArtistPrimary(artistName)
        if (primary.length < 2) return

        // Remove from quick-skip cooldown if user later loves or full-listens to this artist
        clearCooldownArtist(context, primary)

        val map = LinkedHashMap<String, Int>()
        try {
            val raw = prefs(context).getString(KEY_LOVED_ARTISTS, null)
            if (!raw.isNullOrBlank()) {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optInt(k, 0)
                    if (v > 0) map[k] = v
                }
            }
        } catch (_: Throwable) {
        }
        val nextVal = ((map[primary] ?: 0) + delta).coerceIn(1, 5)
        map.remove(primary)
        map[primary] = nextVal
        val entries = if (map.size > MAX_LOVED_ARTISTS) {
            map.entries.toList().takeLast(MAX_LOVED_ARTISTS)
        } else {
            map.entries.toList()
        }
        val outObj = JSONObject()
        for ((k, v) in entries) outObj.put(k, v)
        prefs(context).edit().putString(KEY_LOVED_ARTISTS, outObj.toString()).apply()
    }

    fun getLovedArtistWeights(context: Context): Map<String, Int> {
        val raw = prefs(context).getString(KEY_LOVED_ARTISTS, null) ?: return emptyMap()
        val out = HashMap<String, Int>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optInt(k, 0)
                if (v > 0) out[k] = v
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun clearCooldownArtist(context: Context, normalizedPrimary: String) {
        val raw = prefs(context).getString(KEY_COOLDOWN_ARTISTS, null) ?: return
        try {
            val obj = JSONObject(raw)
            if (obj.has(normalizedPrimary)) {
                obj.remove(normalizedPrimary)
                prefs(context).edit().putString(KEY_COOLDOWN_ARTISTS, obj.toString()).apply()
            }
        } catch (_: Throwable) {
        }
    }

    fun recordQuickSkipArtist(context: Context, artistName: String, cooldownMs: Long = THIRTY_DAYS_MS) {
        val primary = normalizeArtistPrimary(artistName)
        if (primary.length < 2) return
        val now = System.currentTimeMillis()
        val obj = try {
            val raw = prefs(context).getString(KEY_COOLDOWN_ARTISTS, null)
            if (raw.isNullOrBlank()) JSONObject() else JSONObject(raw)
        } catch (_: Throwable) {
            JSONObject()
        }
        val clean = JSONObject()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val exp = obj.optLong(k, 0L)
            if (exp > now) clean.put(k, exp)
        }
        clean.put(primary, now + cooldownMs)
        prefs(context).edit().putString(KEY_COOLDOWN_ARTISTS, clean.toString()).apply()
        recordSessionSkipTick(context)
    }

    /** BeatWall v29.0 — Implicit Habit Brain: 48h gentle cooldown when user skips within 15s. */
    fun recordImplicitShortSkip(context: Context, artistName: String) {
        recordQuickSkipArtist(context, artistName, cooldownMs = 48L * 60L * 60L * 1000L)
    }

    /** BeatWall v29.0 — Implicit Habit Brain: silent +1 affinity boost when user finishes >75% of a track. */
    fun recordImplicitFullListen(context: Context, artistName: String) {
        val primary = normalizeArtistPrimary(artistName)
        if (primary.length < 2) return
        clearCooldownArtist(context, primary)
        resetSessionEnergyBoost(context)
        val obj = try {
            val raw = prefs(context).getString(KEY_LOVED_ARTISTS, null)
            if (raw.isNullOrBlank()) JSONObject() else JSONObject(raw)
        } catch (_: Throwable) {
            JSONObject()
        }
        val cur = obj.optInt(primary, 0)
        obj.put(primary, (cur + 1).coerceAtMost(24))
        prefs(context).edit().putString(KEY_LOVED_ARTISTS, obj.toString()).apply()
    }

    /** BeatWall v29.0 — Tracks top-used moods for the 3-Mood Instant Standby Pre-Warm Cache. */
    fun recordMoodUsage(context: Context, presetId: String) {
        if (presetId.isBlank()) return
        val obj = try {
            val raw = prefs(context).getString("mood_usage_counts_v1", null)
            if (raw.isNullOrBlank()) JSONObject() else JSONObject(raw)
        } catch (_: Throwable) {
            JSONObject()
        }
        obj.put(presetId, obj.optInt(presetId, 0) + 1)
        prefs(context).edit().putString("mood_usage_counts_v1", obj.toString()).apply()
    }

    fun getTopUsedMoodIds(context: Context, limit: Int = 3): List<String> {
        val raw = prefs(context).getString("mood_usage_counts_v1", null)
        val pairs = ArrayList<Pair<String, Int>>()
        if (!raw.isNullOrBlank()) {
            try {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    pairs.add(k to obj.optInt(k, 0))
                }
            } catch (_: Throwable) {}
        }
        val ranked = pairs.sortedByDescending { it.second }.map { it.first }.toMutableList()
        if (MoodPreset.AUTO_PILOT.id !in ranked) ranked.add(0, MoodPreset.AUTO_PILOT.id)
        return ranked.distinct().take(limit)
    }

    fun getCooledDownArtists(context: Context): Set<String> {
        val raw = prefs(context).getString(KEY_COOLDOWN_ARTISTS, null) ?: return emptySet()
        val now = System.currentTimeMillis()
        val out = HashSet<String>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (obj.optLong(k, 0L) > now) out.add(k)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun setAudioRouteContext(context: Context, route: String) {
        prefs(context).edit()
            .putString(KEY_AUDIO_ROUTE, route)
            .putLong(KEY_AUDIO_ROUTE_TS, System.currentTimeMillis())
            .apply()
    }

    fun getRecentAudioRouteContext(context: Context): String {
        val p = prefs(context)
        val ts = p.getLong(KEY_AUDIO_ROUTE_TS, 0L)
        if (System.currentTimeMillis() - ts > ROUTE_TTL_MS) return ""
        return p.getString(KEY_AUDIO_ROUTE, "").orEmpty()
    }

    /** Refreshes route context when triggered from phone widget or app so parked cars never stick in CAR mode. */
    fun refreshPhoneOrBudsRouteContext(context: Context) {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        val hasHeadset = try {
            am?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)?.any { d ->
                d.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    d.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    d.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    d.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    d.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
            } == true
        } catch (_: Throwable) {
            false
        }
        setAudioRouteContext(context, if (hasHeadset) "BUDS" else "PHONE")
    }

    fun getRecentYtSeeds(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_YT_SEED_VAULT, null) ?: return emptyList()
        val out = ArrayList<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotBlank()) out.add(s)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun recordYtSeed(context: Context, seed: String) {
        if (seed.isBlank()) return
        val list = getRecentYtSeeds(context).filterNot { it.equals(seed, ignoreCase = true) }.toMutableList()
        list.add(seed)
        val trimmed = if (list.size > MAX_YT_SEEDS) list.takeLast(MAX_YT_SEEDS) else list
        val arr = JSONArray()
        for (s in trimmed) arr.put(s)
        prefs(context).edit().putString(KEY_YT_SEED_VAULT, arr.toString()).apply()
    }

    fun getRecentYtVideoIds(context: Context): Set<String> {
        val raw = prefs(context).getString(KEY_YT_VIDEO_VAULT, null) ?: return emptySet()
        val out = LinkedHashSet<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotBlank()) out.add(s)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun recordYtVideoId(context: Context, videoId: String) {
        if (videoId.isBlank()) return
        val list = getRecentYtVideoIds(context).filterNot { it == videoId }.toMutableList()
        list.add(videoId)
        val trimmed = if (list.size > MAX_YT_VIDEOS) list.takeLast(MAX_YT_VIDEOS) else list
        val arr = JSONArray()
        for (s in trimmed) arr.put(s)
        prefs(context).edit().putString(KEY_YT_VIDEO_VAULT, arr.toString()).apply()
    }

    /** BeatWall v31.0 — One-time reset of old v30.x burned unplayed vault (keeps login, Loved, Banned, Muted, settings intact). */
    fun migrateServedVaultForV31IfNeeded(context: Context) {
        val sp = prefs(context)
        if (!sp.getBoolean(KEY_SERVED_VAULT_MIGRATED_V31, false)) {
            synchronized(jsonCacheLock) {
                servedTrackCache = null
            }
            sp.edit()
                .remove(KEY_SERVED_VAULT)
                .putBoolean(KEY_SERVED_VAULT_MIGRATED_V31, true)
                .apply()
        }
    }

    private fun loadServedTrackCacheLocked(context: Context): LinkedHashMap<String, Long> {
        servedTrackCache?.let { return it }
        val map = LinkedHashMap<String, Long>()
        val now = System.currentTimeMillis()
        try {
            val raw = prefs(context).getString(KEY_SERVED_VAULT, null)
            if (!raw.isNullOrBlank()) {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val id = keys.next()
                    val exp = obj.optLong(id, 0L)
                    if (exp > now) map[id] = exp
                }
            }
        } catch (_: Throwable) {
        }
        servedTrackCache = map
        return map
    }

    /** BeatWall v31.0 — Real-Play Vault: entries store expireAtMs (3d breather for Silent-Liked tracks, 7d for fast-skipped/normal plays). */
    fun getServedTrackIds(context: Context): Set<String> {
        migrateServedVaultForV31IfNeeded(context)
        val now = System.currentTimeMillis()
        return synchronized(jsonCacheLock) {
            val map = loadServedTrackCacheLocked(context)
            map.entries.removeAll { it.value <= now }
            HashSet(map.keys)
        }
    }

    fun recordServedTrackIds(context: Context, ids: Collection<String>, cooldownMs: Long = SEVEN_DAYS_MS) {
        migrateServedVaultForV31IfNeeded(context)
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        val expireAt = now + cooldownMs.coerceAtLeast(60_000L)
        synchronized(jsonCacheLock) {
            val map = loadServedTrackCacheLocked(context)
            map.entries.removeAll { it.value <= now }
            for (id in ids) {
                if (id.isNotBlank()) map[id] = expireAt
            }
            if (map.size > MAX_VAULT_ENTRIES) {
                val trimmed = map.entries.sortedByDescending { it.value }.take(MAX_VAULT_ENTRIES)
                map.clear()
                for ((k, v) in trimmed) map[k] = v
            }
            val outObj = JSONObject()
            for ((k, v) in map) outObj.put(k, v)
            prefs(context).edit().putString(KEY_SERVED_VAULT, outObj.toString()).apply()
        }
    }

    /** BeatWall v31.7.9 — Normalized song-title key so re-releases/compilations with different Spotify IDs never repeat. */
    fun normalizeTitleKey(title: String): String {
        val cleaned = title.trim().lowercase(java.util.Locale.US)
            .replace(Regex("\\([^)]*\\)"), " ")
            .replace(Regex("\\[[^\\]]*\\]"), " ")
            .replace(Regex("\\s[-–—]\\s.*$"), " ")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
        return if (cleaned.length >= 3) "t:$cleaned" else ""
    }

    fun isServedTrack(servedSet: Set<String>, id: String, title: String): Boolean {
        if (id.isNotBlank() && id in servedSet) return true
        val tKey = normalizeTitleKey(title)
        return tKey.isNotEmpty() && tKey in servedSet
    }

    /** BeatWall v31.7.9 — Silent Like (listened >= 45%): 5-day breather on BOTH trackId and normalized title. */
    fun recordSilentLikedTrackId(context: Context, id: String, title: String = "") {
        val keys = ArrayList<String>(2)
        if (id.isNotBlank()) keys.add(id)
        val tKey = normalizeTitleKey(title)
        if (tKey.isNotEmpty()) keys.add(tKey)
        if (keys.isEmpty()) return
        recordServedTrackIds(context, keys, cooldownMs = 5L * 24L * 60L * 60L * 1000L)
    }

    /** BeatWall v31.7.9 — Fast-skipped (< 25s) or partial play: 7-day cooldown on BOTH trackId and normalized title. */
    fun recordPlayedTrackId(context: Context, id: String, title: String = "") {
        val keys = ArrayList<String>(2)
        if (id.isNotBlank()) keys.add(id)
        val tKey = normalizeTitleKey(title)
        if (tKey.isNotEmpty()) keys.add(tKey)
        if (keys.isEmpty()) return
        recordServedTrackIds(context, keys, cooldownMs = SEVEN_DAYS_MS)
    }

    fun getAutoPlayBtDevices(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_BT_DEVICES, emptySet())?.toSet() ?: emptySet()

    fun setAutoPlayBtDevices(context: Context, names: Set<String>) {
        prefs(context).edit().putStringSet(KEY_BT_DEVICES, names.toSet()).apply()
    }

    fun getLastBtAutoTriggerMs(context: Context): Long =
        prefs(context).getLong(KEY_BT_LAST_TRIGGER, 0L)

    fun setLastBtAutoTriggerMs(context: Context, ts: Long) {
        prefs(context).edit().putLong(KEY_BT_LAST_TRIGGER, ts).apply()
    }

    fun isAndroidAutoAutoPlayEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AA_AUTO_PLAY, true)

    fun setAndroidAutoAutoPlayEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AA_AUTO_PLAY, enabled).apply()
    }

    fun getLastAndroidAutoTriggerMs(context: Context): Long =
        prefs(context).getLong(KEY_AA_LAST_TRIGGER, 0L)

    fun setLastAndroidAutoTriggerMs(context: Context, ts: Long) {
        prefs(context).edit().putLong(KEY_AA_LAST_TRIGGER, ts).apply()
    }

    fun isAndroidAutoReverseResumeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AA_REVERSE_RESUME, true)

    fun setAndroidAutoReverseResumeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AA_REVERSE_RESUME, enabled).apply()
    }

    /** Ring-buffer of the last 12 Track #1 openers so consecutive 8 AM / 1 PM / 5 PM / 8 PM drives never repeat Track #1. */
    fun getRecentOpenerIds(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_RECENT_OPENERS, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split(",").map { it.trim() }.filter { it.isNotBlank() }
    }

    fun recordOpenerId(context: Context, trackId: String, title: String = "") {
        val clean = trackId.trim()
        val tKey = normalizeTitleKey(title)
        val toAdd = listOf(clean, tKey).filter { it.isNotBlank() }
        if (toAdd.isEmpty()) return
        val cur = getRecentOpenerIds(context).filter { it !in toAdd }.toMutableList()
        for (k in toAdd.reversed()) cur.add(0, k)
        val trimmed = cur.take(24).joinToString(",")
        prefs(context).edit().putString(KEY_RECENT_OPENERS, trimmed).apply()
    }

    fun recordLastPlayingSlot(context: Context, slotId: String) {
        prefs(context).edit()
            .putString(KEY_LAST_PLAYING_SLOT_ID, slotId)
            .putLong(KEY_LAST_PLAYING_SLOT_TS, System.currentTimeMillis())
            .apply()
    }

    fun wasPausedInSameSlotWithinMs(context: Context, currentSlotId: String, maxAgeMs: Long): Boolean {
        val p = prefs(context)
        val savedSlot = p.getString(KEY_LAST_PLAYING_SLOT_ID, "").orEmpty()
        val savedTs = p.getLong(KEY_LAST_PLAYING_SLOT_TS, 0L)
        if (savedSlot != currentSlotId || savedTs <= 0L) return false
        return (System.currentTimeMillis() - savedTs) in 0L..maxAgeMs
    }

    fun getMutedArtists(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_MUTED_ARTISTS, emptySet())?.toSet() ?: emptySet()

    fun muteArtist(context: Context, artistName: String) {
        val clean = artistName.trim().lowercase(Locale.US)
        if (clean.isBlank()) return
        val next = getMutedArtists(context).toMutableSet()
        next.add(clean)
        prefs(context).edit().putStringSet(KEY_MUTED_ARTISTS, next).apply()
    }

    fun getDiscoveredGemsCount(context: Context): Int = getServedTrackIds(context).size

    fun recordRecentSearch(context: Context, query: String) {
        val clean = query.trim()
        if (clean.length < 2) return
        val existing = getRecentSearches(context).filterNot { it.equals(clean, ignoreCase = true) }
        val next = (listOf(clean) + existing).take(4)
        val arr = org.json.JSONArray()
        for (q in next) arr.put(q)
        prefs(context).edit().putString(KEY_RECENT_SEARCHES, arr.toString()).apply()
    }

    fun getRecentSearches(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_RECENT_SEARCHES, null) ?: return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotBlank()) out.add(s)
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun recordArtistForMood(context: Context, moodId: String, artistName: String) {
        val cleanArtist = artistName.split(",", "&", "feat.", "ft.", ignoreCase = true).firstOrNull()?.trim().orEmpty()
        if (cleanArtist.length < 2 || moodId.isBlank()) return
        val obj = try {
            val raw = prefs(context).getString(KEY_MOOD_ARTISTS, null)
            if (raw.isNullOrBlank()) JSONObject() else JSONObject(raw)
        } catch (_: Throwable) { JSONObject() }
        val arr = obj.optJSONArray(moodId) ?: org.json.JSONArray()
        val list = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotBlank() && !s.equals(cleanArtist, ignoreCase = true)) list.add(s)
        }
        val next = (listOf(cleanArtist) + list).take(12)
        val outArr = org.json.JSONArray()
        for (a in next) outArr.put(a)
        obj.put(moodId, outArr)
        prefs(context).edit().putString(KEY_MOOD_ARTISTS, obj.toString()).apply()
    }

    fun getTopArtistsForMood(context: Context, moodId: String): List<String> {
        val raw = prefs(context).getString(KEY_MOOD_ARTISTS, null) ?: return emptyList()
        return try {
            val arr = JSONObject(raw).optJSONArray(moodId) ?: return emptyList()
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotBlank()) out.add(s)
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun loadBannedTracksCacheLocked(context: Context): HashMap<String, Long> {
        bannedTracksCache?.let { return it }
        val map = HashMap<String, Long>()
        val now = System.currentTimeMillis()
        try {
            val raw = prefs(context).getString(KEY_BANNED_TRACKS, null)
            if (!raw.isNullOrBlank()) {
                val obj = JSONObject(raw)
                val it = obj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val ts = obj.optLong(k, 0L)
                    if (now - ts <= SIXTY_DAYS_MS) map[k] = ts
                }
            }
        } catch (_: Throwable) {}
        bannedTracksCache = map
        return map
    }

    // BeatWall v26.5: 60-day One-Tap Dislike & Ban Blocklist
    fun banTrack(context: Context, title: String, artist: String) {
        val key = makeLovedTrackKey(title, artist)
        if (key.isBlank() || key == "|") return
        val now = System.currentTimeMillis()
        synchronized(jsonCacheLock) {
            val map = loadBannedTracksCacheLocked(context)
            map.entries.removeAll { now - it.value > SIXTY_DAYS_MS }
            map[key] = now
            val cleaned = JSONObject()
            for ((k, ts) in map) cleaned.put(k, ts)
            prefs(context).edit().putString(KEY_BANNED_TRACKS, cleaned.toString()).apply()
        }
    }

    fun isTrackBanned(context: Context, title: String, artist: String): Boolean {
        val key = makeLovedTrackKey(title, artist)
        if (key.isBlank() || key == "|") return false
        val now = System.currentTimeMillis()
        return synchronized(jsonCacheLock) {
            val ts = loadBannedTracksCacheLocked(context)[key] ?: return@synchronized false
            ts > 0L && (now - ts) <= SIXTY_DAYS_MS
        }
    }

    fun getBannedTracksCount(context: Context): Int {
        val now = System.currentTimeMillis()
        return synchronized(jsonCacheLock) {
            val map = loadBannedTracksCacheLocked(context)
            map.entries.removeAll { now - it.value > SIXTY_DAYS_MS }
            map.size
        }
    }

    fun removeArtistFromMood(context: Context, moodId: String, artistName: String) {
        val cleanArtist = artistName.split(",", "&", "feat.", "ft.", ignoreCase = true).firstOrNull()?.trim().orEmpty()
        if (cleanArtist.length < 2 || moodId.isBlank()) return
        val raw = prefs(context).getString(KEY_MOOD_ARTISTS, null) ?: return
        try {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray(moodId) ?: return
            val outArr = JSONArray()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotBlank() && !s.equals(cleanArtist, ignoreCase = true)) outArr.put(s)
            }
            obj.put(moodId, outArr)
            prefs(context).edit().putString(KEY_MOOD_ARTISTS, obj.toString()).apply()
        } catch (_: Throwable) {}
    }

    fun getTotalMoodArtistsCount(context: Context): Int {
        val raw = prefs(context).getString(KEY_MOOD_ARTISTS, null) ?: return 0
        return try {
            val obj = JSONObject(raw)
            var count = 0
            val it = obj.keys()
            while (it.hasNext()) {
                count += obj.optJSONArray(it.next())?.length() ?: 0
            }
            count
        } catch (_: Throwable) { 0 }
    }

    fun clearAllNegativeSignals(context: Context) {
        synchronized(jsonCacheLock) {
            bannedTracksCache = null
        }
        prefs(context).edit()
            .remove(KEY_BANNED_TRACKS)
            .remove(KEY_MUTED_ARTISTS)
            .remove(KEY_COOLDOWN_ARTISTS)
            .apply()
    }

    fun clearTasteDna(context: Context) {
        synchronized(jsonCacheLock) {
            lovedTracksCache = null
        }
        prefs(context).edit()
            .remove(KEY_LOVED_ARTISTS)
            .remove(KEY_MOOD_ARTISTS)
            .remove(KEY_LOVED_TRACKS)
            .apply()
    }

    private fun loadCachedMoodQueuesLocked(context: Context): HashMap<String, List<Triple<String, String, String>>> {
        cachedMoodQueuesCache?.let { return it }
        val map = HashMap<String, List<Triple<String, String, String>>>()
        val raw = prefs(context).getString(KEY_CACHED_MOOD_QUEUES, null)
        if (!raw.isNullOrBlank()) {
            try {
                val root = JSONObject(raw)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val moodId = keys.next()
                    val arr = root.optJSONArray(moodId) ?: continue
                    val out = ArrayList<Triple<String, String, String>>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val u = o.optString("u", "")
                        if (u.isNotBlank()) out.add(Triple(u, o.optString("t", ""), o.optString("a", "")))
                    }
                    map[moodId] = out
                }
            } catch (_: Throwable) {}
        }
        cachedMoodQueuesCache = map
        return map
    }

    // BeatWall v26.5: Per-Mood Dead-Zone Cache & Live Android Auto Queue Snapshot
    fun saveCachedMoodQueue(context: Context, moodId: String, items: List<Triple<String, String, String>>) {
        if (moodId.isBlank() || items.isEmpty()) return
        val trimmed = items.take(36)
        synchronized(jsonCacheLock) {
            val map = loadCachedMoodQueuesLocked(context)
            map[moodId] = trimmed
            val root = JSONObject()
            for ((k, list) in map) {
                val arr = JSONArray()
                for ((uri, title, artist) in list) {
                    arr.put(JSONObject().put("u", uri).put("t", title).put("a", artist))
                }
                root.put(k, arr)
            }
            prefs(context).edit().putString(KEY_CACHED_MOOD_QUEUES, root.toString()).apply()
        }
    }

    fun getCachedMoodQueue(context: Context, moodId: String): List<Triple<String, String, String>> {
        return synchronized(jsonCacheLock) {
            loadCachedMoodQueuesLocked(context)[moodId]?.toList() ?: emptyList()
        }
    }

    fun saveActiveQueue(context: Context, queueLabel: String, items: List<Triple<String, String, String>>) {
        val arr = JSONArray()
        for ((uri, title, artist) in items.take(60)) {
            arr.put(JSONObject().put("u", uri).put("t", title).put("a", artist))
        }
        val obj = JSONObject().put("label", queueLabel).put("tracks", arr)
        prefs(context).edit().putString(KEY_ACTIVE_QUEUE_JSON, obj.toString()).apply()
    }

    fun getActiveQueue(context: Context): Pair<String, List<Triple<String, String, String>>> {
        val raw = prefs(context).getString(KEY_ACTIVE_QUEUE_JSON, null) ?: return Pair("Up Next", emptyList())
        return try {
            val obj = JSONObject(raw)
            val label = obj.optString("label", "Up Next")
            val arr = obj.optJSONArray("tracks") ?: return Pair(label, emptyList())
            val out = ArrayList<Triple<String, String, String>>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("u", "")
                if (u.isNotBlank()) out.add(Triple(u, o.optString("t", ""), o.optString("a", "")))
            }
            Pair(label, out)
        } catch (_: Throwable) { Pair("Up Next", emptyList()) }
    }

    // BeatWall v26.5: Per-Device Bluetooth Default Moods & Sleep Fade Duration
    fun getCarDefaultMoodId(context: Context): String =
        prefs(context).getString(KEY_CAR_DEFAULT_MOOD, MoodPreset.AUTO_PILOT.id) ?: MoodPreset.AUTO_PILOT.id

    fun setCarDefaultMoodId(context: Context, moodId: String) {
        prefs(context).edit().putString(KEY_CAR_DEFAULT_MOOD, moodId).apply()
    }

    fun getBudsDefaultMoodId(context: Context): String =
        prefs(context).getString(KEY_BUDS_DEFAULT_MOOD, MoodPreset.AUTO_PILOT.id) ?: MoodPreset.AUTO_PILOT.id

    fun setBudsDefaultMoodId(context: Context, moodId: String) {
        prefs(context).edit().putString(KEY_BUDS_DEFAULT_MOOD, moodId).apply()
    }

    fun getSleepDefaultMinutes(context: Context): Int =
        prefs(context).getInt(KEY_SLEEP_DEFAULT_MIN, 30).coerceIn(15, 60)

    fun getCachedLikedTracksJson(context: Context): String? {
        val p = prefs(context)
        val ts = p.getLong(KEY_LIKED_CACHE_TS, 0L)
        if (ts <= 0L || System.currentTimeMillis() - ts > LIKED_CACHE_TTL_MS) return null
        return p.getString(KEY_LIKED_CACHE_JSON, null)?.takeIf { it.isNotBlank() }
    }

    fun saveCachedLikedTracksJson(context: Context, json: String) {
        prefs(context).edit()
            .putString(KEY_LIKED_CACHE_JSON, json)
            .putLong(KEY_LIKED_CACHE_TS, System.currentTimeMillis())
            .apply()
    }

    fun invalidateLikedTracksCache(context: Context) {
        prefs(context).edit().putLong(KEY_LIKED_CACHE_TS, 0L).apply()
    }

    fun setSleepDefaultMinutes(context: Context, mins: Int) {
        prefs(context).edit().putInt(KEY_SLEEP_DEFAULT_MIN, mins.coerceIn(15, 60)).apply()
    }

    // ==================== BeatWall v30.0: Personal AI DJ Settings ====================

    fun isAiDjEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AI_DJ_ENABLED, true)

    fun setAiDjEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AI_DJ_ENABLED, enabled).apply()
    }

    fun getGeminiApiKey(context: Context): String =
        prefs(context).getString(KEY_GEMINI_API_KEY, "").orEmpty().trim()

    fun setGeminiApiKey(context: Context, key: String) {
        prefs(context).edit().putString(KEY_GEMINI_API_KEY, key.trim()).apply()
        AiDjBrain.clearCooldowns()
    }

    fun getGeminiModelId(context: Context): String {
        val sp = prefs(context)
        val saved = sp.getString(KEY_GEMINI_MODEL_ID, DEFAULT_GEMINI_MODEL)
            .orEmpty().trim().ifBlank { DEFAULT_GEMINI_MODEL }
        if (!sp.getBoolean(KEY_GEMINI_MODEL_MIGRATED_V3154, false)) {
            if (saved.equals("gemini-3.1-flash-lite", ignoreCase = true) ||
                saved.equals("gemini-3.1-flash-lite-preview", ignoreCase = true)
            ) {
                sp.edit()
                    .putString(KEY_GEMINI_MODEL_ID, DEFAULT_GEMINI_MODEL)
                    .putBoolean(KEY_GEMINI_MODEL_MIGRATED_V3154, true)
                    .apply()
                return DEFAULT_GEMINI_MODEL
            }
            sp.edit().putBoolean(KEY_GEMINI_MODEL_MIGRATED_V3154, true).apply()
        }
        return saved
    }

    fun setGeminiModelId(context: Context, model: String) {
        val clean = model.trim().ifBlank { DEFAULT_GEMINI_MODEL }
        prefs(context).edit().putString(KEY_GEMINI_MODEL_ID, clean).apply()
        AiDjBrain.clearCooldowns()
    }

    fun getGroqApiKey(context: Context): String =
        prefs(context).getString(KEY_GROQ_API_KEY, "").orEmpty().trim()

    fun setGroqApiKey(context: Context, key: String) {
        prefs(context).edit().putString(KEY_GROQ_API_KEY, key.trim()).apply()
        AiDjBrain.clearCooldowns()
    }

    fun getGroqModelId(context: Context): String =
        prefs(context).getString(KEY_GROQ_MODEL_ID, DEFAULT_GROQ_MODEL)
            .orEmpty().trim().ifBlank { DEFAULT_GROQ_MODEL }

    fun setGroqModelId(context: Context, model: String) {
        val clean = model.trim().ifBlank { DEFAULT_GROQ_MODEL }
        prefs(context).edit().putString(KEY_GROQ_MODEL_ID, clean).apply()
        AiDjBrain.clearCooldowns()
    }

    fun getRecentLovedLabels(context: Context, max: Int = 3): List<String> {
        val raw = prefs(context).getString(KEY_LOVED_TRACKS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<String>(max)
            for (i in 0 until arr.length()) {
                if (out.size >= max) break
                val s = arr.optString(i, "").trim()
                if (s.isNotBlank()) out.add(s.replace("|", " - "))
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // ==================== BeatWall v31.5: AI DJ Note & Custom Vibe Pill ====================

    fun setLastAiCurateReason(context: Context, presetLabel: String, reason: String) {
        val cleanReason = reason.trim().take(140)
        if (cleanReason.isBlank()) return
        prefs(context).edit()
            .putString(KEY_LAST_AI_CURATE_PRESET, presetLabel.trim().take(32))
            .putString(KEY_LAST_AI_CURATE_REASON, cleanReason)
            .apply()
    }

    fun getLastAiCurateReason(context: Context): String =
        prefs(context).getString(KEY_LAST_AI_CURATE_REASON, "").orEmpty().trim()

    fun getLastAiCuratePreset(context: Context): String =
        prefs(context).getString(KEY_LAST_AI_CURATE_PRESET, "").orEmpty().trim()

    fun getCustomVibeQuery(context: Context): String =
        prefs(context).getString(KEY_CUSTOM_VIBE_QUERY, "").orEmpty().trim()

    fun setCustomVibeQuery(context: Context, query: String) {
        prefs(context).edit().putString(KEY_CUSTOM_VIBE_QUERY, query.trim().take(120)).apply()
    }

    fun getSpotifyQuotaCooldownUntilMs(context: Context): Long =
        prefs(context).getLong(KEY_SPOTIFY_QUOTA_UNTIL_MS, 0L)

    fun setSpotifyQuotaCooldownUntilMs(context: Context, untilMs: Long) {
        prefs(context).edit().putLong(KEY_SPOTIFY_QUOTA_UNTIL_MS, untilMs).apply()
    }

    // ==================== BeatWall v31.9: True Up Next & Disk Pre-Warm Cache ====================

    private const val KEY_AA_HIDE_PLAYED_QUEUE = "aa_hide_played_queue"
    private const val KEY_PREWARM_ROLL_PREFIX = "prewarm_roll_"

    fun isHidePlayedQueueEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AA_HIDE_PLAYED_QUEUE, true)

    fun setHidePlayedQueueEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AA_HIDE_PLAYED_QUEUE, enabled).apply()
    }

    fun savePreWarmedRollJson(context: Context, presetId: String, json: String) {
        prefs(context).edit().putString("$KEY_PREWARM_ROLL_PREFIX$presetId", json).apply()
    }

    fun getPreWarmedRollJson(context: Context, presetId: String): String =
        prefs(context).getString("$KEY_PREWARM_ROLL_PREFIX$presetId", "").orEmpty()

    fun clearPreWarmedRollJson(context: Context, presetId: String) {
        prefs(context).edit().remove("$KEY_PREWARM_ROLL_PREFIX$presetId").apply()
    }

    // ==================== BeatWall v31.9.3: High-Energy Bias & Skip-Energy Auto-Boost ====================

    private const val KEY_HIGH_ENERGY_BIAS = "high_energy_bias_v3193"
    private const val KEY_SESSION_SKIP_TIMESTAMPS = "session_skip_ts_v3193"
    private const val SESSION_SKIP_WINDOW_MS = 15L * 60L * 1000L

    fun isHighEnergyBiasEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HIGH_ENERGY_BIAS, true)

    fun setHighEnergyBiasEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_HIGH_ENERGY_BIAS, enabled).apply()
    }

    fun recordSessionSkipTick(context: Context) {
        val now = System.currentTimeMillis()
        val raw = prefs(context).getString(KEY_SESSION_SKIP_TIMESTAMPS, "").orEmpty()
        val recent = raw.split(',')
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { now - it in 0..SESSION_SKIP_WINDOW_MS }
            .takeLast(5) + now
        prefs(context).edit().putString(KEY_SESSION_SKIP_TIMESTAMPS, recent.joinToString(",")).apply()
    }

    fun getSessionEnergyBoost(context: Context): Float {
        val now = System.currentTimeMillis()
        val raw = prefs(context).getString(KEY_SESSION_SKIP_TIMESTAMPS, "").orEmpty()
        if (raw.isBlank()) return 0f
        val count = raw.split(',')
            .mapNotNull { it.trim().toLongOrNull() }
            .count { now - it in 0..SESSION_SKIP_WINDOW_MS }
        return if (count >= 2) 0.10f else 0f
    }

    fun resetSessionEnergyBoost(context: Context) {
        prefs(context).edit().remove(KEY_SESSION_SKIP_TIMESTAMPS).apply()
    }
}
