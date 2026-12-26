package com.beatwall.lyrics.spotify

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

object SpotifyAuthManager {
    const val REDIRECT_URI = "beatwall://spotify-callback"
    @Volatile var lastTokenFailureWasNetwork: Boolean = false
        private set
    private val refreshMutex = Mutex()
    private const val AUTH_URL = "https://accounts.spotify.com/authorize"
    private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
    private const val SCOPES =
        "user-read-private user-library-read user-library-modify user-read-recently-played user-top-read user-follow-read " +
            "playlist-read-private playlist-modify-private playlist-modify-public " +
            "user-modify-playback-state user-read-playback-state"

    fun buildAuthorizeUri(context: Context): Uri? {
        val clientId = SpotifyPrefsStore.getClientId(context)
        if (clientId.isBlank()) return null

        val verifierBytes = ByteArray(64)
        SecureRandom().nextBytes(verifierBytes)
        val verifier = Base64.encodeToString(
            verifierBytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val stateBytes = ByteArray(24)
        SecureRandom().nextBytes(stateBytes)
        val oauthState = Base64.encodeToString(
            stateBytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        SpotifyPrefsStore.setCodeVerifier(context, verifier)
        SpotifyPrefsStore.setOAuthState(context, oauthState)

        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(
            digest,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )

        return Uri.parse(AUTH_URL).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("state", oauthState)
            .appendQueryParameter("scope", SCOPES)
            .build()
    }

    suspend fun handleCallbackUri(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        val expectedState = SpotifyPrefsStore.getOAuthState(context)
        val returnedState = uri.getQueryParameter("state").orEmpty()
        val error = uri.getQueryParameter("error")
        if (!error.isNullOrBlank()) {
            SpotifyPrefsStore.clearPkceTransient(context)
            return@withContext Result.failure(IllegalStateException("Spotify login cancelled ($error)"))
        }
        if (expectedState.isBlank() || returnedState != expectedState) {
            SpotifyPrefsStore.clearPkceTransient(context)
            return@withContext Result.failure(IllegalStateException("OAuth state mismatch — please try connecting again"))
        }
        val code = uri.getQueryParameter("code")
        if (code.isNullOrBlank()) {
            SpotifyPrefsStore.clearPkceTransient(context)
            return@withContext Result.failure(IllegalStateException("Missing authorization code"))
        }
        val clientId = SpotifyPrefsStore.getClientId(context)
        val verifier = SpotifyPrefsStore.getCodeVerifier(context)
        SpotifyPrefsStore.clearPkceTransient(context)
        if (clientId.isBlank() || verifier.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Missing Client ID or PKCE verifier"))
        }

        val form = "grant_type=authorization_code" +
            "&code=${enc(code)}" +
            "&redirect_uri=${enc(REDIRECT_URI)}" +
            "&client_id=${enc(clientId)}" +
            "&code_verifier=${enc(verifier)}"

        val (httpCode, body) = postForm(TOKEN_URL, form)
        if (httpCode != 200 || body.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException("Token exchange failed (HTTP $httpCode)"))
        }
        val json = JSONObject(body)
        val access = json.optString("access_token", "")
        val refresh = json.optString("refresh_token", "")
        val expiresIn = json.optLong("expires_in", 3600L)
        if (access.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Empty access token"))
        }
        SpotifyPrefsStore.saveTokens(context, access, refresh, expiresIn)
        SpotifyPrefsStore.invalidateLikedTracksCache(context)
        SpotifyMoodEngine.invalidateTasteAndPreWarmCache()
        val profile = fetchAndSaveProfile(context, access)
        Result.success(profile ?: "Spotify Connected")
    }

    suspend fun getValidAccessToken(context: Context): String? = withContext(Dispatchers.IO) {
        val current = SpotifyPrefsStore.getAccessToken(context)
        val expiresAt = SpotifyPrefsStore.getExpiresAtMs(context)
        if (current.isNotBlank() && System.currentTimeMillis() < expiresAt - 300_000L) {
            return@withContext current
        }
        refreshAccessTokenLocked(context, forceRefresh = false, rejectedToken = null)
    }

    private val syncRefreshLock = Any()

    suspend fun forceRefreshAccessToken(context: Context, rejectedToken: String): String? = withContext(Dispatchers.IO) {
        refreshAccessTokenLocked(context, forceRefresh = true, rejectedToken = rejectedToken)
    }

    /** Non-blocking-safe (for IO threads) synchronous single 401 refresh without runBlocking. */
    fun forceRefreshAccessTokenSync(context: Context, rejectedToken: String): String? = synchronized(syncRefreshLock) {
        val recheck = SpotifyPrefsStore.getAccessToken(context)
        val recheckExp = SpotifyPrefsStore.getExpiresAtMs(context)
        if (recheck.isNotBlank() && recheck != rejectedToken && System.currentTimeMillis() < recheckExp - 60_000L) {
            return@synchronized recheck
        }
        val refresh = SpotifyPrefsStore.getRefreshToken(context)
        val clientId = SpotifyPrefsStore.getClientId(context)
        if (refresh.isBlank() || clientId.isBlank()) return@synchronized null
        val form = "grant_type=refresh_token" +
            "&refresh_token=${enc(refresh)}" +
            "&client_id=${enc(clientId)}"
        var (httpCode, body) = postForm(TOKEN_URL, form)
        if (httpCode == -1 || httpCode >= 500) {
            try { Thread.sleep(1_000L) } catch (_: InterruptedException) {}
            val retry = postForm(TOKEN_URL, form)
            httpCode = retry.first
            body = retry.second
        }
        if (httpCode != 200 || body.isNullOrBlank()) {
            lastTokenFailureWasNetwork = (httpCode == -1 || httpCode >= 500)
            DriveDiagnosticsLog.record(context, "AUTH_REFRESH", "ok=false http=$httpCode net=$lastTokenFailureWasNetwork force=true", flushNow = true, channel = DiagChannel.BRAIN)
            return@synchronized null
        }
        lastTokenFailureWasNetwork = false
        val json = try { JSONObject(body) } catch (_: Throwable) { return@synchronized null }
        val newAccess = json.optString("access_token", "")
        val newRefresh = json.optString("refresh_token", "")
        val expiresIn = json.optLong("expires_in", 3600L)
        if (newAccess.isBlank()) return@synchronized null
        SpotifyPrefsStore.saveTokens(context, newAccess, newRefresh.ifBlank { refresh }, expiresIn)
        DriveDiagnosticsLog.record(context, "AUTH_REFRESH", "ok=true expiresIn=${expiresIn}s force=true", channel = DiagChannel.BRAIN)
        newAccess
    }

    private suspend fun refreshAccessTokenLocked(
        context: Context,
        forceRefresh: Boolean,
        rejectedToken: String?
    ): String? {
        return refreshMutex.withLock {
            val recheck = SpotifyPrefsStore.getAccessToken(context)
            val recheckExp = SpotifyPrefsStore.getExpiresAtMs(context)
            if (forceRefresh) {
                if (recheck.isNotBlank() && recheck != rejectedToken && System.currentTimeMillis() < recheckExp - 60_000L) {
                    return@withLock recheck
                }
            } else if (recheck.isNotBlank() && System.currentTimeMillis() < recheckExp - 300_000L) {
                return@withLock recheck
            }
            val refresh = SpotifyPrefsStore.getRefreshToken(context)
            val clientId = SpotifyPrefsStore.getClientId(context)
            if (refresh.isBlank() || clientId.isBlank()) return@withLock null

            val form = "grant_type=refresh_token" +
                "&refresh_token=${enc(refresh)}" +
                "&client_id=${enc(clientId)}"
            var (httpCode, body) = postForm(TOKEN_URL, form)
            // BeatWall v31.7.11: 2 progressive retries (1.2s + 2.2s) survive Wi-Fi -> 5G driveway handovers cleanly
            val retryBackoffs = longArrayOf(1_200L, 2_200L)
            for (waitMs in retryBackoffs) {
                if (httpCode != -1 && httpCode < 500) break
                delay(waitMs)
                val retry = postForm(TOKEN_URL, form)
                httpCode = retry.first
                body = retry.second
            }
            if (httpCode != 200 || body.isNullOrBlank()) {
                lastTokenFailureWasNetwork = (httpCode == -1 || httpCode >= 500)
                DriveDiagnosticsLog.record(context, "AUTH_REFRESH", "ok=false http=$httpCode net=$lastTokenFailureWasNetwork", flushNow = true, channel = DiagChannel.BRAIN)
                return@withLock null
            }
            lastTokenFailureWasNetwork = false

            val json = JSONObject(body)
            val newAccess = json.optString("access_token", "")
            val newRefresh = json.optString("refresh_token", "")
            val expiresIn = json.optLong("expires_in", 3600L)
            if (newAccess.isBlank()) return@withLock null

            SpotifyPrefsStore.saveTokens(context, newAccess, newRefresh.ifBlank { refresh }, expiresIn)
            DriveDiagnosticsLog.record(context, "AUTH_REFRESH", "ok=true expiresIn=${expiresIn}s force=$forceRefresh", channel = DiagChannel.BRAIN)
            newAccess
        }
    }

    suspend fun testConnection(context: Context): Result<String> = withContext(Dispatchers.IO) {
        val token = getValidAccessToken(context)
            ?: return@withContext Result.failure(IllegalStateException("Not connected yet"))
        val name = fetchAndSaveProfile(context, token)
            ?: return@withContext Result.failure(IllegalStateException("Spotify rejected token (check Premium & Dashboard Redirect URI)"))
        val topOk = checkEndpointOk(token, "https://api.spotify.com/v1/me/top/artists?limit=1")
        val followOk = checkEndpointOk(token, "https://api.spotify.com/v1/me/following?type=artist&limit=1")
        val topMark = if (topOk) "✓" else "✗"
        val followMark = if (followOk) "✓" else "✗"
        Result.success("$name · Top $topMark · Following $followMark")
    }

    private fun checkEndpointOk(accessToken: String, urlStr: String): Boolean {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 5000
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        return try {
            conn.responseCode == 200
        } catch (_: Throwable) {
            false
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchAndSaveProfile(context: Context, accessToken: String): String? {
        val conn = (URL("https://api.spotify.com/v1/me").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4000
            readTimeout = 4000
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        return try {
            if (conn.responseCode == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val id = json.optString("id", "")
                val name = json.optString("display_name", "").ifBlank { id }
                val product = json.optString("product", "")
                if (id.isNotBlank()) {
                    SpotifyPrefsStore.saveUserProfile(context, id, name)
                }
                if (product.isNotBlank()) "$name ($product)" else name
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun postForm(urlStr: String, formBody: String): Pair<Int, String?> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        return try {
            conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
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

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
