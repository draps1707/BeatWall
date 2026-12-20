package com.beatwall.lyrics.spotify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class AutoPilotAiDirective(
    val djBadge: String,
    val extraQueries: List<String>,
    val targetEnergy: Float?,
    val targetBpm: Float?,
    val excludeTerms: List<String>
)

/**
 * BeatWall v30.0 — Tier 2 Dual-Pass Cloud AI DJ Brain.
 * - Pass 1 (Planner): Google Gemini (default `gemini-3.1-flash-lite`, 1.2s hard cap,
 *   auto-failover to Groq `openai/gpt-oss-20b` -> Tier 1 LocalSearchBrain).
 * - Pass 2 (Curator): Groq (default `openai/gpt-oss-20b` with reasoning_effort="low", 800ms cap)
 *   to prune off-vibe tracks and pick the best Track #1 opener like a human DJ.
 * - Context-Aware Auto-Pilot DJ: Fresh time + audio-route + taste directive on Auto-Pilot rolls.
 */
object AiDjBrain {

    private const val GEMINI_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val GROQ_CHAT_URL = "https://api.groq.com/openai/v1/chat/completions"
    private const val RATE_LIMIT_COOLDOWN_MS = 15L * 60L * 1000L
    @Volatile private var geminiRateLimitedUntilMs: Long = 0L
    @Volatile private var groqRateLimitedUntilMs: Long = 0L

    fun planSearch(
        context: Context,
        rawQuery: String,
        modeFilter: SearchModeFilter = SearchModeFilter.AUTO,
        nowTitle: String? = null,
        nowArtist: String? = null
    ): DjSearchBlueprint {
        // Always run Tier 1 (< 5 ms) first as instant baseline + offline guarantee
        val local = LocalSearchBrain.analyze(context, rawQuery, modeFilter, nowTitle, nowArtist)

        if (!SpotifyPrefsStore.isAiDjEnabled(context)) return local

        val geminiKey = SpotifyPrefsStore.getGeminiApiKey(context)
        val groqKey = SpotifyPrefsStore.getGroqApiKey(context)
        if (geminiKey.isBlank() && groqKey.isBlank()) return local

        // Fast-path: skip cloud Pass 1 on dead-simple 1-2 word exact song/album lookups when mode is locked
        val words = local.cleanQuery.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if ((modeFilter == SearchModeFilter.SONG || modeFilter == SearchModeFilter.ALBUM) &&
            words.size <= 2 && local.excludeTerms.isEmpty()
        ) {
            return local
        }

        val route = SpotifyPrefsStore.getRecentAudioRouteContext(context)
        val timeWin = MoodDialMatrix.detectLiveWindow(context).label
        val prompt = buildPlannerPrompt(rawQuery, modeFilter, nowTitle, nowArtist, route, timeWin)

        var jsonText: String? = null
        var usedTier = "Local"

        if (geminiKey.isNotBlank()) {
            val model = SpotifyPrefsStore.getGeminiModelId(context)
            jsonText = callGeminiJson(geminiKey, model, prompt, timeoutMs = 1_250)
            if (!jsonText.isNullOrBlank()) usedTier = "Gemini"
        }
        if (jsonText.isNullOrBlank() && groqKey.isNotBlank()) {
            val model = SpotifyPrefsStore.getGroqModelId(context)
            jsonText = callGroqJson(groqKey, model, prompt, timeoutMs = 1_100)
            if (!jsonText.isNullOrBlank()) usedTier = "Groq"
        }
        if (jsonText.isNullOrBlank()) {
            DriveDiagnosticsLog.record(context, "AI_PLAN", "tier=Local_fallback q='${rawQuery.take(32)}' mode=${modeFilter.name}", channel = DiagChannel.BRAIN)
            return local
        }

        DriveDiagnosticsLog.record(context, "AI_PLAN", "tier=$usedTier q='${rawQuery.take(32)}' mode=${modeFilter.name}", channel = DiagChannel.BRAIN)
        return mergeCloudBlueprint(local, jsonText, usedTier)
    }

    /**
     * Pass 2 — Ultra-Fast Groq Tracklist Curator (~150–300 ms, 800 ms hard timeout).
     * Scans fetched Spotify candidates + ReccoBeats BPM/energy, drops off-vibe tracks,
     * and orders the strongest Track #1 opener first.
     */
    fun curateTracklistWithGroq(
        context: Context,
        blueprint: DjSearchBlueprint,
        candidates: List<SpotifyTrackCandidate>,
        physics: Map<String, TrackAudioPhysics>
    ): List<SpotifyTrackCandidate> {
        if (!SpotifyPrefsStore.isAiDjEnabled(context)) return candidates
        if (!blueprint.needsGroqPass2 || candidates.size < 8) return candidates

        val groqKey = SpotifyPrefsStore.getGroqApiKey(context)
        val geminiKey = SpotifyPrefsStore.getGeminiApiKey(context)
        if (groqKey.isBlank() && geminiKey.isBlank()) return candidates

        val slice = candidates.take(28)
        val listText = buildString {
            for ((idx, t) in slice.withIndex()) {
                val p = physics[t.id]
                val physTag = if (p != null) " | ${p.tempo.toInt()}bpm E=${String.format(Locale.US, "%.2f", p.energy)}" else ""
                append(idx).append("|").append(t.name.take(36)).append(" - ").append(t.primaryArtistName.take(24)).append(physTag).append("\n")
            }
        }

        val prompt = """
You are a sharp Indian & global music DJ curating a Spotify queue.
User request: "${blueprint.rawQuery}" (intent=${blueprint.intent}, allowRemixes=${blueprint.allowRemixesMashups}, exclude=${blueprint.excludeTerms.joinToString(",")}).
Below are candidate tracks formatted as index|Title - Artist|BPM Energy.
Drop off-vibe tracks (wrong mood/energy, slow temple chants for energetic requests, karaoke/covers, wrong language) and pick up to 20 best indices in ideal DJ opener-first order.
OPENER RULE: Put an instant-hook, universally loved 3–5 min masterpiece as Track #1 (no slow 10-min intros), then widen Tracks #3–#20 into a rich long-drive flow.
Return ONLY valid JSON: {"keep":[0,3,5,...]}
Tracks:
$listText
""".trimIndent()

        val rawJson = if (groqKey.isNotBlank()) {
            callGroqJson(groqKey, SpotifyPrefsStore.getGroqModelId(context), prompt, timeoutMs = 850)
        } else {
            callGeminiJson(geminiKey, SpotifyPrefsStore.getGeminiModelId(context), prompt, timeoutMs = 900)
        }
        if (rawJson.isNullOrBlank()) return candidates

        return try {
            val obj = parseSafeJsonObject(rawJson) ?: return candidates
            val arr = obj.optJSONArray("keep") ?: return candidates
            val picked = ArrayList<SpotifyTrackCandidate>(arr.length())
            val seen = HashSet<Int>()
            for (i in 0 until arr.length()) {
                val idx = arr.optInt(i, -1)
                if (idx in slice.indices && seen.add(idx)) {
                    picked.add(slice[idx])
                }
            }
            if (picked.size < 6) return candidates
            // Append remaining non-dropped candidates only if needed for cushion
            if (picked.size < 14) {
                for ((idx, t) in slice.withIndex()) {
                    if (picked.size >= 16) break
                    if (idx !in seen) picked.add(t)
                }
            }
            picked
        } catch (_: Throwable) {
            candidates
        }
    }

    /**
     * Context-Aware Auto-Pilot DJ: sends a tiny snapshot of time-of-day, audio route
     * (Mahindra Android Auto / Buds2 Pro / Speaker), and recent loved/skipped artists to Gemini
     * for a fresh, non-repetitive human DJ angle.
     */
    fun planAutoPilotDirective(context: Context): AutoPilotAiDirective? {
        if (!SpotifyPrefsStore.isAiDjEnabled(context)) return null
        val geminiKey = SpotifyPrefsStore.getGeminiApiKey(context)
        val groqKey = SpotifyPrefsStore.getGroqApiKey(context)
        if (geminiKey.isBlank() && groqKey.isBlank()) return null

        val microSlot = MoodDialMatrix.detectMicroSlot(context)
        val timeWin = microSlot.shortLabel
        val dow = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_WEEK)
        val dayType = if (dow == java.util.Calendar.SATURDAY || dow == java.util.Calendar.SUNDAY) "Weekend" else "Weekday"
        val route = SpotifyPrefsStore.getRecentAudioRouteContext(context).ifBlank { "PHONE" }
        val loved = SpotifyPrefsStore.getRecentLovedLabels(context, max = 3).joinToString("; ").ifBlank { "Hindi, Odia, English" }
        val skipped = SpotifyPrefsStore.getMutedArtists(context).take(3).joinToString(", ").ifBlank { "none" }

        val prompt = """
You are a personal Indian & global Spotify DJ for a listener in Odisha, India (loves Hindi, Odia, Sambalpuri, South Indian, English, Instrumental, Devotional; NO Sufi/Ghazal/Urdu).
Context: microSlot=${microSlot.name} ($timeWin), day=$dayType, audioRoute=$route, sacredLocked=${microSlot.isSacredLocked}, recentLoved=[$loved], avoid=[$skipped].
CRITICAL MORNING SACRED LOCK (4:30 AM – 10:30 AM): Whenever sacredLocked=true, ALWAYS curate 100% family/elder-safe Hindu Sanatan Devotional songs (Bhakti, Stotram, Shakti Tandav, Jagannath/Shiv/Ram/Ganesh/Hanuman/Devi bhajans) EVEN on Weekends and EVEN when audioRoute is CAR — NEVER pick Bollywood/pop/party songs and NEVER pick Christian, Christmas, Carol, Gospel, Church, or Yeshu/Masih songs!
DAILY COMMUTE ANCHORS: ~1 PM = warm 2000s Gold/Odia/Hindi; ~5 PM = Sambalpuri & Odisha groove; ~8 PM = Long Drive/2000s/Modern Hindi; Late Night in CAR = alert smooth highway cruise (never sleepy lullabies).
Create a fresh, non-repetitive DJ set angle right now.
Return ONLY JSON: {"dj_badge":"short 3-word label","extra_queries":["query1","query2"],"target_energy":0.65,"target_bpm":110,"exclude":["term"]}
""".trimIndent()

        val rawJson = if (geminiKey.isNotBlank()) {
            callGeminiJson(geminiKey, SpotifyPrefsStore.getGeminiModelId(context), prompt, timeoutMs = 1_000)
        } else {
            callGroqJson(groqKey, SpotifyPrefsStore.getGroqModelId(context), prompt, timeoutMs = 950)
        }
        if (rawJson.isNullOrBlank()) return null

        return try {
            val o = parseSafeJsonObject(rawJson) ?: return null
            val badge = o.optString("dj_badge", "").trim().take(28)
            val queries = jsonStringList(o.optJSONArray("extra_queries")).take(2)
            if (queries.isEmpty()) return null
            val tE = if (o.has("target_energy") && !o.isNull("target_energy")) o.optDouble("target_energy", 0.6).toFloat().coerceIn(0.1f, 0.98f) else null
            val tBpm = if (o.has("target_bpm") && !o.isNull("target_bpm")) o.optDouble("target_bpm", 108.0).toFloat().coerceIn(60f, 170f) else null
            val ex = jsonStringList(o.optJSONArray("exclude")).take(4)
            AutoPilotAiDirective(
                djBadge = if (badge.isNotBlank()) "DJ · $badge" else "DJ · $timeWin",
                extraQueries = queries,
                targetEnergy = tE,
                targetBpm = tBpm,
                excludeTerms = ex
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 1-Tap API Key & ReccoBeats Health Test for BeatWall Settings UI.
     */
    fun testConnectivity(context: Context): String {
        geminiRateLimitedUntilMs = 0L
        groqRateLimitedUntilMs = 0L
        val parts = ArrayList<String>(3)
        val gKey = SpotifyPrefsStore.getGeminiApiKey(context)
        val gModel = SpotifyPrefsStore.getGeminiModelId(context)
        if (gKey.isNotBlank()) {
            val res = callGeminiJson(gKey, gModel, "Return JSON {\"ok\":true}", timeoutMs = 3_500)
            parts.add(if (!res.isNullOrBlank()) "Gemini ($gModel) ✓" else "Gemini ($gModel) ✕")
        } else {
            parts.add("Gemini: not set")
        }

        val qKey = SpotifyPrefsStore.getGroqApiKey(context)
        val qModel = SpotifyPrefsStore.getGroqModelId(context)
        if (qKey.isNotBlank()) {
            val res = callGroqJson(qKey, qModel, "Return JSON {\"ok\":true}", timeoutMs = 3_500)
            parts.add(if (!res.isNullOrBlank()) "Groq ($qModel) ✓" else "Groq ($qModel) ✕")
        } else {
            parts.add("Groq: not set")
        }

        val reccoOk = ReccoBeatsClient.pingHealth(timeoutMs = 2_000)
        parts.add(if (reccoOk) "ReccoBeats ✓" else "ReccoBeats ✕")
        return parts.joinToString("  ·  ")
    }

    private fun buildPlannerPrompt(
        rawQuery: String,
        modeFilter: SearchModeFilter,
        nowTitle: String?,
        nowArtist: String?,
        route: String,
        timeWin: String
    ): String {
        val nowCtx = if (!nowTitle.isNullOrBlank()) "$nowTitle by ${nowArtist.orEmpty()}" else "none"
        return """
You are a personal Indian & global Spotify DJ query planner.
User query: "$rawQuery"
Mode lock: ${modeFilter.name}
Currently playing: $nowCtx | Route: ${route.ifBlank { "PHONE" }} | Window: $timeWin
Rules:
- Support English, Hindi, Hinglish, Odia, Sambalpuri, South Indian, Devotional, DJ/Mashup, lyrics-to-song identification. Never suggest Sufi/Ghazal/Urdu.
- Valid Spotify /v1/search operators ONLY: artist:, track:, album:, year:YYYY-YYYY, uppercase NOT. Never use label:. Avoid genre: for regional Indian/Odia/DJ queries.
- If user asks for remix/DJ/mashup, set allow_remixes_mashups=true and target real DJ/mashup phrasing.
- wallpaper_mood must be one of: ENERGETIC, DJ_EDM, UNPLUGGED, HINDI, ODIA, SAMBALPURI, SOUTH_FOLK, ENGLISH, GOLD_2000S, SACRED, CLASSICAL, SOOTHING, SHAKTI_TANDAV, MONSOON_DRIVE, MASHUPS, AUTO_PILOT.
- arc_mode must be one of: BUILD_PEAK, CRUISE, WIND_DOWN, TWO_ACT.
Return ONLY valid JSON:
{"intent":"CONTEXT_MOOD","operator_queries":["..."],"broad_queries":["...","..."],"yt_music_query":"...","allow_remixes_mashups":false,"exclude_terms":["..."],"min_energy":null,"max_energy":null,"target_energy":0.7,"target_bpm":115,"arc_mode":"CRUISE","wallpaper_mood":"HINDI","dj_badge":"DJ · Shiv Tandav","seed_from_now":false}
""".trimIndent()
    }

    private fun mergeCloudBlueprint(local: DjSearchBlueprint, rawJson: String, tier: String): DjSearchBlueprint {
        return try {
            val o = parseSafeJsonObject(rawJson) ?: return local
            val intent = o.optString("intent", local.intent).trim().ifBlank { local.intent }
            val opQ = jsonStringList(o.optJSONArray("operator_queries")).take(2).ifEmpty { local.spotifyOperatorQueries }
            val broadQ = (jsonStringList(o.optJSONArray("broad_queries")).take(3) + local.spotifyBroadQueries).distinct().take(4)
            val ytQ = o.optString("yt_music_query", "").trim().ifBlank { local.ytMusicQuery }
            val allowRemix = if (o.has("allow_remixes_mashups")) o.optBoolean("allow_remixes_mashups", local.allowRemixesMashups) else local.allowRemixesMashups
            val excludes = (local.excludeTerms + jsonStringList(o.optJSONArray("exclude_terms"))).map { it.lowercase(Locale.US) }.distinct().take(8)
            val minE = optNullableFloat(o, "min_energy", 0f, 1f) ?: local.minEnergy
            val maxE = optNullableFloat(o, "max_energy", 0f, 1f) ?: local.maxEnergy
            val targetE = optNullableFloat(o, "target_energy", 0f, 1f) ?: local.targetEnergy
            val targetBpm = optNullableFloat(o, "target_bpm", 55f, 195f) ?: local.targetBpm
            val arc = DjArcMode.fromId(o.optString("arc_mode", local.arcMode.id))
            val wpMood = parseMoodPresetOrNull(o.optString("wallpaper_mood", "")) ?: local.wallpaperMood
            val rawBadge = o.optString("dj_badge", "").trim().take(28)
            val badgeLow = rawBadge.lowercase(Locale.US)
            val badge = if (rawBadge.isBlank() || badgeLow.contains("short label") || badgeLow.contains("vibe title") || rawBadge.contains("<")) {
                local.djBadge
            } else rawBadge
            val seedNow = o.optBoolean("seed_from_now", local.seedFromNowPlaying)
            val needsPass2 = intent !in setOf("EXACT_SONG", "ALBUM") || excludes.isNotEmpty() || allowRemix

            local.copy(
                intent = intent,
                spotifyOperatorQueries = opQ,
                spotifyBroadQueries = broadQ,
                ytMusicQuery = ytQ,
                allowRemixesMashups = allowRemix,
                excludeTerms = excludes,
                minEnergy = minE,
                maxEnergy = maxE,
                targetEnergy = targetE,
                targetBpm = targetBpm,
                arcMode = arc,
                wallpaperMood = wpMood,
                djBadge = badge,
                needsGroqPass2 = needsPass2,
                sourceTier = tier,
                seedFromNowPlaying = seedNow
            )
        } catch (_: Throwable) {
            local
        }
    }

    private fun callGeminiJson(apiKey: String, modelId: String, prompt: String, timeoutMs: Int): String? {
        if (System.currentTimeMillis() < geminiRateLimitedUntilMs) return null
        val cleanModel = modelId.trim().ifBlank { SpotifyPrefsStore.DEFAULT_GEMINI_MODEL }
        val urlStr = "$GEMINI_BASE/${URLEncoder.encode(cleanModel, "UTF-8")}:generateContent?key=${URLEncoder.encode(apiKey.trim(), "UTF-8")}"
        return try {
            val payload = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                ))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.25)
                    put("maxOutputTokens", 360)
                    put("responseMimeType", "application/json")
                })
            }
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = conn.responseCode
                if (code == 429) {
                    geminiRateLimitedUntilMs = System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS
                }
                val text = if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val root = JSONObject(body)
                    root.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text", "")
                        ?.trim()
                } else null
                text?.takeIf { it.isNotBlank() }
            } finally {
                try { conn.disconnect() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun callGroqJson(apiKey: String, modelId: String, prompt: String, timeoutMs: Int): String? {
        if (System.currentTimeMillis() < groqRateLimitedUntilMs) return null
        val cleanModel = modelId.trim().ifBlank { SpotifyPrefsStore.DEFAULT_GROQ_MODEL }
        return try {
            val payload = JSONObject().apply {
                put("model", cleanModel)
                put("temperature", 0.2)
                put("max_completion_tokens", 360)
                if (cleanModel.contains("gpt-oss", ignoreCase = true)) {
                    put("reasoning_effort", "low")
                }
                put("response_format", JSONObject().put("type", "json_object"))
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", "Return ONLY compact valid JSON with no markdown fences."))
                    put(JSONObject().put("role", "user").put("content", prompt))
                })
            }
            val conn = (URL(GROQ_CHAT_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = conn.responseCode
                if (code == 429) {
                    groqRateLimitedUntilMs = System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS
                }
                val text = if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val root = JSONObject(body)
                    root.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content", "")
                        ?.trim()
                } else null
                text?.takeIf { it.isNotBlank() }
            } finally {
                try { conn.disconnect() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseSafeJsonObject(raw: String): JSONObject? {
        val stripped = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = stripped.indexOf('{')
        val end = stripped.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return JSONObject(stripped.substring(start, end + 1))
    }

    private fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotBlank()) out.add(s)
        }
        return out
    }

    private fun optNullableFloat(o: JSONObject, key: String, min: Float, max: Float): Float? {
        if (!o.has(key) || o.isNull(key)) return null
        val v = o.optDouble(key, Double.NaN)
        return if (v.isNaN()) null else v.toFloat().coerceIn(min, max)
    }

    private fun parseMoodPresetOrNull(raw: String): MoodPreset? {
        val clean = raw.trim().uppercase(Locale.US)
        if (clean.isBlank()) return null
        return MoodPreset.values().firstOrNull { it.name == clean || it.id.equals(clean, ignoreCase = true) }
    }
}
