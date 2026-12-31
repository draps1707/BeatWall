package com.beatwall.lyrics.spotify

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class TrackAudioPhysics(
    val spotifyId: String,
    val energy: Float,
    val tempo: Float,
    val danceability: Float,
    val acousticness: Float,
    val instrumentalness: Float,
    val key: Int
)

/**
 * BeatWall v30.0 — Free ReccoBeats Audio-Physics & Seed Recommendation Client
 * (https://api.reccobeats.com/v1/ — $0, no API key required, accepts Spotify Track IDs directly).
 * Restores real BPM/energy/acousticness physics filtering, DJ energy-curve sequencing, and
 * negativeSeeds-powered Double-Skip Live Pivoting.
 */
object ReccoBeatsClient {

    private const val BASE_URL = "https://api.reccobeats.com/v1"
    private const val MAX_CACHE_ENTRIES = 600
    private const val FAILURE_COOLDOWN_MS = 60_000L
    private val cacheLock = Any()
    private val physicsCache = object : LinkedHashMap<String, TrackAudioPhysics>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackAudioPhysics>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }
    @Volatile private var cooldownUntilMs: Long = 0L

    fun getCachedPhysics(spotifyId: String): TrackAudioPhysics? = synchronized(cacheLock) {
        physicsCache[spotifyId]
    }

    fun fetchAudioFeaturesBatch(
        spotifyIds: List<String>,
        timeoutMs: Int = 850
    ): Map<String, TrackAudioPhysics> {
        val unique = spotifyIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (unique.isEmpty()) return emptyMap()

        val result = HashMap<String, TrackAudioPhysics>(unique.size)
        val missing = ArrayList<String>()
        synchronized(cacheLock) {
            for (id in unique) {
                val cached = physicsCache[id]
                if (cached != null) result[id] = cached else missing.add(id)
            }
        }
        if (missing.isEmpty() || System.currentTimeMillis() < cooldownUntilMs) return result

        // ReccoBeats accepts CSV ?ids=... up to ~40 IDs per request
        val batch = missing.take(40)
        val joined = batch.joinToString(",") { URLEncoder.encode(it, "UTF-8") }
        val urlStr = "$BASE_URL/audio-features?ids=$joined"

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(body)
                val arr = root.optJSONArray("content") ?: root.optJSONArray("audio_features") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val href = o.optString("href", "")
                    val spId = extractSpotifyId(href).ifBlank { o.optString("spotifyId", o.optString("id", "")) }
                    if (spId.isBlank()) continue
                    val phys = TrackAudioPhysics(
                        spotifyId = spId,
                        energy = o.optDouble("energy", 0.5).toFloat().coerceIn(0f, 1f),
                        tempo = o.optDouble("tempo", 105.0).toFloat().coerceIn(40f, 220f),
                        danceability = o.optDouble("danceability", 0.5).toFloat().coerceIn(0f, 1f),
                        acousticness = o.optDouble("acousticness", 0.3).toFloat().coerceIn(0f, 1f),
                        instrumentalness = o.optDouble("instrumentalness", 0.0).toFloat().coerceIn(0f, 1f),
                        key = o.optInt("key", -1)
                    )
                    synchronized(cacheLock) {
                        physicsCache[spId] = phys
                    }
                    result[spId] = phys
                }
                cooldownUntilMs = 0L
            } else if (code == 429 || code >= 500) {
                cooldownUntilMs = System.currentTimeMillis() + FAILURE_COOLDOWN_MS
            }
        } catch (_: Throwable) {
            cooldownUntilMs = System.currentTimeMillis() + FAILURE_COOLDOWN_MS
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
        return result
    }

    /**
     * Fetches recommended Spotify Track IDs from ReccoBeats using positive seeds,
     * optional negativeSeeds (e.g. double-skipped tracks), and target energy/tempo.
     */
    fun fetchRecommendationCandidates(
        seeds: List<String>,
        negativeSeeds: List<String> = emptyList(),
        targetEnergy: Float? = null,
        targetTempo: Float? = null,
        size: Int = 18,
        timeoutMs: Int = 950
    ): List<SpotifyTrackCandidate> {
        val cleanSeeds = seeds.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(5)
        if (cleanSeeds.isEmpty()) return emptyList()

        val sb = StringBuilder("$BASE_URL/track/recommendation?size=${size.coerceIn(5, 40)}")
        sb.append("&seeds=").append(cleanSeeds.joinToString(",") { URLEncoder.encode(it, "UTF-8") })
        val cleanNeg = negativeSeeds.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(5)
        if (cleanNeg.isNotEmpty()) {
            sb.append("&negativeSeeds=").append(cleanNeg.joinToString(",") { URLEncoder.encode(it, "UTF-8") })
        }
        if (targetEnergy != null) {
            sb.append("&energy=").append(String.format(java.util.Locale.US, "%.2f", targetEnergy.coerceIn(0f, 1f)))
        }
        if (targetTempo != null) {
            sb.append("&tempo=").append(String.format(java.util.Locale.US, "%.0f", targetTempo.coerceIn(50f, 200f)))
        }

        val out = ArrayList<SpotifyTrackCandidate>()
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(sb.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(body)
                val arr = root.optJSONArray("content") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val href = o.optString("href", "")
                    val spId = extractSpotifyId(href)
                    val title = o.optString("trackTitle", o.optString("name", "")).trim()
                    if (spId.isBlank() || title.isBlank()) continue
                    val artistsArr = o.optJSONArray("artists")
                    val firstArt = artistsArr?.optJSONObject(0)
                    val artName = firstArt?.optString("name", "")?.trim().orEmpty()
                    val artHref = firstArt?.optString("href", "").orEmpty()
                    val artId = extractSpotifyId(artHref)
                    val durationMs = o.optLong("durationMs", 210_000L).coerceAtLeast(30_000L)
                    val pop = o.optInt("popularity", 55).coerceIn(0, 100)
                    out.add(
                        SpotifyTrackCandidate(
                            id = spId,
                            uri = "spotify:track:$spId",
                            name = title,
                            albumName = "",
                            primaryArtistId = artId,
                            primaryArtistName = artName,
                            popularity = pop,
                            durationMs = durationMs
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            // Silent fail-open
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
        return out
    }

    /**
     * Quick reachability check used by Settings -> Test AI Keys.
     */
    fun pingHealth(timeoutMs: Int = 1_500): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$BASE_URL/audio-features?ids=4cOdK2wGLETKBW3PvgPWqT").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("Accept", "application/json")
            }
            conn.responseCode in 200..299
        } catch (_: Throwable) {
            false
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    /**
     * Real DJ Energy-Curve & BPM Sequencing:
     * Orders a queue along a natural DJ arc using BPM (tempo), energy, and pitch class (key)
     * instead of jarring flat-random transitions.
     */
    fun sequenceDjArc(
        tracks: List<SpotifyTrackCandidate>,
        physics: Map<String, TrackAudioPhysics>,
        arcMode: DjArcMode,
        isSleepFade: Boolean
    ): List<SpotifyTrackCandidate> {
        if (tracks.size < 4 || physics.size < 3) return tracks

        val effectiveMode = if (isSleepFade) DjArcMode.WIND_DOWN else arcMode
        val withPhys = tracks.filter { physics.containsKey(it.id) }
        val withoutPhys = tracks.filterNot { physics.containsKey(it.id) }
        if (withPhys.size < 4) return tracks

        val ordered = when (effectiveMode) {
            DjArcMode.WIND_DOWN -> {
                // Smoothly step energy and BPM downward song-by-song
                withPhys.sortedByDescending { t ->
                    val p = physics[t.id]
                    if (p != null) (p.energy * 0.65f) + ((p.tempo / 180f) * 0.35f) else 0.5f
                }
            }
            DjArcMode.TWO_ACT -> {
                // First half high-energy peak act, second half smooth wind-down act
                val sorted = withPhys.sortedByDescending { (physics[it.id]?.energy ?: 0.5f) }
                val mid = sorted.size / 2
                val act1 = smoothBpmWalk(sorted.take(mid), physics)
                val act2 = sorted.drop(mid).sortedByDescending { (physics[it.id]?.energy ?: 0.5f) }
                act1 + act2
            }
            DjArcMode.BUILD_PEAK -> {
                // Keep Track #1 (strongest DJ opener), then smooth BPM/energy build into peak & breather
                val opener = withPhys.firstOrNull() ?: return tracks
                val rest = withPhys.drop(1).sortedByDescending { (physics[it.id]?.energy ?: 0.5f) }
                val peakCount = (rest.size * 0.65f).toInt().coerceAtLeast(2)
                val peakTracks = smoothBpmWalk(rest.take(peakCount), physics, anchor = opener)
                val breatherTracks = smoothBpmWalk(rest.drop(peakCount), physics, anchor = peakTracks.lastOrNull() ?: opener)
                listOf(opener) + peakTracks + breatherTracks
            }
            DjArcMode.CRUISE -> {
                // Keep Track #1 opener and walk smoothly through BPM + energy neighbors
                smoothBpmWalk(withPhys, physics)
            }
        }

        // Interleave any tracks missing ReccoBeats physics gently into the second half
        if (withoutPhys.isEmpty()) return ordered
        val merged = ArrayList<SpotifyTrackCandidate>(tracks.size)
        merged.addAll(ordered)
        var insertAt = (ordered.size / 2).coerceAtLeast(2)
        for (extra in withoutPhys) {
            merged.add(insertAt.coerceAtMost(merged.size), extra)
            insertAt += 2
        }
        return merged
    }

    private fun smoothBpmWalk(
        pool: List<SpotifyTrackCandidate>,
        physics: Map<String, TrackAudioPhysics>,
        anchor: SpotifyTrackCandidate? = null
    ): List<SpotifyTrackCandidate> {
        if (pool.size <= 2) return pool
        val remaining = pool.toMutableList()
        val result = ArrayList<SpotifyTrackCandidate>(pool.size)
        var current = anchor ?: remaining.removeAt(0).also { result.add(it) }

        while (remaining.isNotEmpty()) {
            val curP = physics[current.id]
            val nextIdx = if (curP == null) {
                0
            } else {
                remaining.indices.minByOrNull { idx ->
                    val cand = remaining[idx]
                    val p = physics[cand.id] ?: return@minByOrNull 10f
                    val bpmDiff = abs(p.tempo - curP.tempo) / 40f
                    val energyDiff = abs(p.energy - curP.energy) * 2.2f
                    val keyPenalty = if (curP.key >= 0 && p.key >= 0 && curP.key != p.key && abs(curP.key - p.key) != 5 && abs(curP.key - p.key) != 7) 0.15f else 0f
                    val sameArtistPenalty = if (cand.primaryArtistId.isNotBlank() && cand.primaryArtistId == current.primaryArtistId) 1.8f else 0f
                    bpmDiff + energyDiff + keyPenalty + sameArtistPenalty
                } ?: 0
            }
            current = remaining.removeAt(nextIdx)
            result.add(current)
        }
        return result
    }

    private fun extractSpotifyId(href: String): String {
        if (href.isBlank()) return ""
        val clean = href.substringBefore("?").trimEnd('/')
        val last = clean.substringAfterLast('/')
        return if (last.length in 15..28 && last.all { it.isLetterOrDigit() }) last else ""
    }
}
