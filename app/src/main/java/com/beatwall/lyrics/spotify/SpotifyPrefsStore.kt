package com.beatwall.lyrics.spotify

import android.content.Context
import org.json.JSONObject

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
    private const val KEY_PURE_EXPLORER = "pure_explorer_mode"
    private const val KEY_LAST_DNA = "last_dna_label"
    private const val KEY_SERVED_VAULT = "served_track_vault_v1"
    private const val NINETY_DAYS_MS = 90L * 24L * 60L * 60L * 1000L
    private const val MAX_VAULT_ENTRIES = 1200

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

    /** True = 100% unheard tracks; False = Balanced (80% unheard + 20% forgotten library gems). */
    fun isPureExplorer(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PURE_EXPLORER, true)

    fun setPureExplorer(context: Context, pure: Boolean) {
        prefs(context).edit().putBoolean(KEY_PURE_EXPLORER, pure).apply()
    }

    fun getLastDnaLabel(context: Context): String =
        prefs(context).getString(KEY_LAST_DNA, "").orEmpty()

    fun setLastDnaLabel(context: Context, label: String) {
        prefs(context).edit().putString(KEY_LAST_DNA, label).apply()
    }

    /** Returns all track IDs served by MoodDial within the last 90 days. */
    fun getServedTrackIds(context: Context): Set<String> {
        val raw = prefs(context).getString(KEY_SERVED_VAULT, null) ?: return emptySet()
        val now = System.currentTimeMillis()
        val out = HashSet<String>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val ts = obj.optLong(id, 0L)
                if (now - ts <= NINETY_DAYS_MS) {
                    out.add(id)
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun recordServedTrackIds(context: Context, ids: Collection<String>) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        val map = LinkedHashMap<String, Long>()
        try {
            val raw = prefs(context).getString(KEY_SERVED_VAULT, null)
            if (!raw.isNullOrBlank()) {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val id = keys.next()
                    val ts = obj.optLong(id, 0L)
                    if (now - ts <= NINETY_DAYS_MS) {
                        map[id] = ts
                    }
                }
            }
        } catch (_: Throwable) {
        }
        for (id in ids) {
            if (id.isNotBlank()) map[id] = now
        }
        val trimmed = if (map.size > MAX_VAULT_ENTRIES) {
            map.entries.sortedByDescending { it.value }.take(MAX_VAULT_ENTRIES)
        } else {
            map.entries.toList()
        }
        val outObj = JSONObject()
        for ((k, v) in trimmed) outObj.put(k, v)
        prefs(context).edit().putString(KEY_SERVED_VAULT, outObj.toString()).apply()
    }
}
