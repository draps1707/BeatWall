package com.beatwall.lyrics.spotify

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class YtResolvedTrack(
    val videoId: String,
    val queryUsed: String,
    val source: String
)

/**
 * BeatWall v22.6+ — Zero-Key YouTube Music Track & Radio Resolver
 *
 * Resolves a real, fresh YouTube Music song videoId from public YouTube Music
 * search (InnerTube WEB_REMIX) with standard YouTube search HTML fallback,
 * enabling direct `https://music.youtube.com/watch?v=<id>&list=RDAMVM<id>`
 * instant auto-play + 50-track algorithmic radio.
 */
object YouTubeMusicResolver {

    private const val YTM_SEARCH_URL = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false"
    // InnerTube filter parameter for YouTube Music "Songs" tab
    private const val PARAMS_SONGS_ONLY = "EgWKAQIIAWoKEAMQBBAJEAoQBQ%3D%3D"
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

    private val VIDEO_ID_REGEX = Regex("\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"")

    fun resolveFreshTrack(context: Context, plan: MoodRollPlan): YtResolvedTrack? {
        val recentSeeds = SpotifyPrefsStore.getRecentYtSeeds(context)
            .map { it.lowercase(Locale.US) }
            .toSet()

        val orderedLabels = plan.queries
            .map { it.orbitLabel.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val primaryQuery = orderedLabels.firstOrNull { it.lowercase(Locale.US) !in recentSeeds }
            ?: orderedLabels.firstOrNull()
            ?: "Raag Yaman instrumental"

        val backupQuery = orderedLabels.firstOrNull { !it.equals(primaryQuery, ignoreCase = true) }

        val recentVideoIds = SpotifyPrefsStore.getRecentYtVideoIds(context)

        val candidatesToTry = listOfNotNull(primaryQuery, backupQuery)
        for (query in candidatesToTry) {
            // 1. YouTube Music InnerTube (Songs-only first for clean audio tracks)
            val ytmSongs = searchYtMusicInnerTube(query, songsOnly = true)
            val pick1 = pickFreshVideoId(ytmSongs, recentVideoIds)
            if (pick1 != null) {
                SpotifyPrefsStore.recordYtSeed(context, query)
                SpotifyPrefsStore.recordYtVideoId(context, pick1)
                return YtResolvedTrack(pick1, query, "ytm_songs")
            }

            // 2. YouTube Music InnerTube (Unfiltered — catches stotrams, classical recitals, DJ sets)
            val ytmAll = searchYtMusicInnerTube(query, songsOnly = false)
            val pick2 = pickFreshVideoId(ytmAll, recentVideoIds)
            if (pick2 != null) {
                SpotifyPrefsStore.recordYtSeed(context, query)
                SpotifyPrefsStore.recordYtVideoId(context, pick2)
                return YtResolvedTrack(pick2, query, "ytm_all")
            }

            // 3. Fallback: Standard YouTube search HTML extraction
            val ytWeb = searchYouTubeWebHtml(query)
            val pick3 = pickFreshVideoId(ytWeb, recentVideoIds)
            if (pick3 != null) {
                SpotifyPrefsStore.recordYtSeed(context, query)
                SpotifyPrefsStore.recordYtVideoId(context, pick3)
                return YtResolvedTrack(pick3, query, "yt_web")
            }
        }
        return null
    }

    /**
     * BeatWall v23.3 — Resolve a specific song (for "More Like This Song" instant RDAMVM radio).
     * Picks the top matching song videoId (preferring a fresh adjacent result if exact #1 was just played).
     */
    fun resolveSpecificTrack(context: Context, title: String, artist: String): YtResolvedTrack? {
        val query = listOf(title.trim(), artist.trim()).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return null

        val ytmSongs = searchYtMusicInnerTube(query, songsOnly = true)
        val best1 = ytmSongs.firstOrNull()
        if (best1 != null) {
            SpotifyPrefsStore.recordYtVideoId(context, best1)
            return YtResolvedTrack(best1, query, "ytm_radio_seed")
        }

        val ytmAll = searchYtMusicInnerTube(query, songsOnly = false)
        val best2 = ytmAll.firstOrNull()
        if (best2 != null) {
            SpotifyPrefsStore.recordYtVideoId(context, best2)
            return YtResolvedTrack(best2, query, "ytm_radio_all")
        }

        val ytWeb = searchYouTubeWebHtml(query)
        val best3 = ytWeb.firstOrNull()
        if (best3 != null) {
            SpotifyPrefsStore.recordYtVideoId(context, best3)
            return YtResolvedTrack(best3, query, "yt_radio_web")
        }
        return null
    }

    private fun pickFreshVideoId(ids: List<String>, recentVideoIds: Set<String>): String? {
        if (ids.isEmpty()) return null
        val topPool = ids.take(8)
        val freshPool = topPool.filter { it !in recentVideoIds }
        if (freshPool.isNotEmpty()) {
            // Pick randomly from top 4 fresh results for variety while staying on-mood
            val varietyPool = freshPool.take(4)
            return varietyPool.random()
        }
        return topPool.random()
    }

    private fun searchYtMusicInnerTube(query: String, songsOnly: Boolean): List<String> {
        var conn: HttpURLConnection? = null
        return try {
            val clientObj = JSONObject().apply {
                put("clientName", "WEB_REMIX")
                put("clientVersion", "1.20260101.01.00")
                put("hl", "en")
                put("gl", "IN")
            }
            val payload = JSONObject().apply {
                put("context", JSONObject().put("client", clientObj))
                put("query", query)
                if (songsOnly) {
                    put("params", PARAMS_SONGS_ONLY)
                }
            }

            conn = (URL(YTM_SEARCH_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 3500
                readTimeout = 3500
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Origin", "https://music.youtube.com")
                setRequestProperty("Referer", "https://music.youtube.com/")
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("X-YouTube-Client-Name", "67")
                setRequestProperty("X-YouTube-Client-Version", "1.20260101.01.00")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            if (conn.responseCode !in 200..299) return emptyList()
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            extractVideoIds(body)
        } catch (_: Throwable) {
            emptyList()
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun searchYouTubeWebHtml(query: String): List<String> {
        var conn: HttpURLConnection? = null
        return try {
            val enc = URLEncoder.encode("$query audio song", "UTF-8")
            val url = URL("https://www.youtube.com/results?search_query=$enc")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3500
                readTimeout = 3500
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept-Language", "en-IN,en;q=0.9")
            }
            if (conn.responseCode !in 200..299) return emptyList()
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            extractVideoIds(body)
        } catch (_: Throwable) {
            emptyList()
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun extractVideoIds(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        for (match in VIDEO_ID_REGEX.findAll(raw)) {
            val id = match.groupValues.getOrNull(1) ?: continue
            if (id.length == 11) {
                seen.add(id)
                if (seen.size >= 14) break
            }
        }
        return seen.toList()
    }
}
