package com.beatwall.lyrics.spotify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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

    private const val MOOD_DIRECTIVE_CACHE_TTL_MS = 45L * 60L * 1000L
    private data class CachedMoodDirective(val directive: AutoPilotAiDirective, val createdAtMs: Long)
    private val moodDirectiveCache = ConcurrentHashMap<String, CachedMoodDirective>()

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

    /** BeatWall v31.4 — Mood-specific purity & era-balance charter injected into Universal AI Curator. */
    private fun moodPurityRuleFor(preset: MoodPreset?, isMorningSacred: Boolean): String {
        if (isMorningSacred && (preset == null || preset == MoodPreset.AUTO_PILOT || preset == MoodPreset.SACRED)) {
            return "STRICT MORNING SACRED LOCK: Keep ONLY genuine Hindu/Sanatan devotional bhajans, aartis, stotrams, mantras, or morning classical ragas (classic + 2018-2026 new-gen Odia Jagannath/Tarini/Samaleswari & pan-India bhakti). DROP EVERY romantic, movie, or Odia/Hindi pop album song EVEN IF sung by Namita Agrawal, Udit Narayan, Kumar Bapi, Humane Sagar, Anuradha Paudwal, or Jubin Nautiyal. DROP Christmas/Gospel/Sufi/Ghazal."
        }
        return when (preset) {
            MoodPreset.SACRED -> "TEMPLE BHAKTI PURITY: Keep ONLY serene, soulful devotional bhajans, aartis, stotrams, and chants (45% classics + 55% new-gen 2018-2026 Odia & pan-India). DROP all romantic/movie album songs (even by dual-genre singers) and DROP aggressive rock/rap."
            MoodPreset.SHAKTI_TANDAV -> "SHAKTI TANDAV PURITY: Keep ONLY fierce, goosebump, orchestral/rock/percussive Hindu power devotional stotrams & anthems (Shiv, Hanuman, Ganesh, Devi, Narasimha, Ram). DROP slow sleepy chants, romantic/movie songs, and non-devotional rock."
            MoodPreset.ODIA -> "ODIA ALBUMS PURITY: Keep ONLY pure Odia romantic/melody/cinema songs (45% 90s-2000s classics + 55% new-gen Humane Sagar, Swayam Padhi, Aseema Panda, Kuldeep Pattanaik, Satyajeet Pradhan, Diptirekha). DROP bhajans/devotional, Hindi/Bollywood, and loud DJ remixes."
            MoodPreset.SAMBALPURI -> "SAMBALPURI PURITY: Keep ONLY authentic Western Odisha Sambalpuri folk & modern dance hits (classic + new-gen). DROP Hindi/Bollywood leaks, slow Coastal Odia ballads, and bhajans."
            MoodPreset.HINDI -> "HINDI SOUL PURITY: Keep ONLY rich modern (55%) & evergreen (45%) Hindi melodies. DROP pure instrumentals, club remixes, Sufi/Ghazal, and non-Hindi leaks."
            MoodPreset.GOLD_2000S -> "2000S GOLD PURITY: Keep ONLY authentic 2000-2014 Bollywood nostalgia hits (KK, Emraan Hashmi era, Pritam, Mohit Chauhan, Sonu, Atif, Shaan, Himesh). DROP 2020s Reels pop, foreign pop, and remixes."
            MoodPreset.SOUTH_FOLK -> "SOUTH CINEMA PURITY: Keep ONLY authentic Telugu/Tamil/Kannada/Malayalam mass bangers & melodies (classic + 2020-2026). DROP unrelated Bollywood tracks."
            MoodPreset.MONSOON_DRIVE -> "LONG DRIVE PURITY: Keep smooth highway/rain cruising tracks across Hindi, Odia, and soft Indie. DROP jarring EDM drops, sleepy meditation, and sad dirges."
            MoodPreset.ENGLISH -> "ENGLISH POP/ROCK PURITY: Keep ONLY English pop/rock/indie classics & modern hits (plus occasional iconic Spanish/Latin). DROP Hindi/Desi/K-Pop/Turkish/Arabic leaks."
            MoodPreset.ENERGETIC -> "POWER MIX PURITY: Keep ONLY high-energy adrenaline anthems across Indian, South mass, and English rock/pop. DROP slow acoustic, sad ballads, classical, and bhajans."
            MoodPreset.DJ_EDM -> "DJ & BASS PURITY: Keep ONLY real club remixes, EDM festival drops, and high-bass dance tracks. DROP slow un-remixed originals, classical, and slowed+reverb junk."
            MoodPreset.MASHUPS -> "MASHUPS PURITY: Keep ONLY real Bollywood/Indian DJ mashups, medleys, and non-stop megamixes. DROP single un-remixed slow songs and karaoke."
            MoodPreset.UNPLUGGED -> "UNPLUGGED PURITY: Keep ONLY genuine acoustic, Coke Studio, MTV Unplugged, and live stripped sessions. DROP heavy studio club tracks and devotional chants."
            MoodPreset.CLASSICAL -> "CLASSICAL PURITY: Keep ONLY pure Hindustani/Carnatic ragas, flute/sitar/santoor, Odissi classical, or Western orchestral masterpieces. DROP church choirs/hymns and movie item songs."
            MoodPreset.SOOTHING -> "NIGHT CALM PURITY: Keep ONLY genuinely sleep-safe ambient, soft piano, rain, and gentle instrumental calm. DROP jolting vocals, heavy beats, and breakup pop."
            MoodPreset.AUTO_PILOT -> "BEATFLOW ADAPTIVE: Match the exact time-slot DNA and route; blend ~45% classics + ~55% fresh 2018-2026 voices; drop off-vibe leaks, karaoke, and Sufi/Ghazal/Christmas."
            null -> "Match the user's exact request strictly; drop karaoke/covers, wrong language, and off-vibe tracks."
        }
    }

    /**
     * Pass 2 — BeatWall v31.4 Universal Mood-Aware Groq Tracklist Curator (~250–450 ms, 850 ms hard timeout).
     * Runs on ALL 16 moods, BeatFlow, Prewarm, Search & Pivot.
     * Sends Title + Artist + Album + BPM/Energy + Closed-Loop Taste Fingerprint, drops off-vibe leaks
     * WITHOUT ever re-injecting rejected tracks, maximizes artist/album diversity, and logs Black-Box telemetry.
     */
    fun curateTracklistWithGroq(
        context: Context,
        blueprint: DjSearchBlueprint,
        candidates: List<SpotifyTrackCandidate>,
        physics: Map<String, TrackAudioPhysics>,
        isMorningSacred: Boolean = false
    ): List<SpotifyTrackCandidate> {
        if (!SpotifyPrefsStore.isAiDjEnabled(context)) return candidates
        if (!blueprint.needsGroqPass2 || candidates.size < 6) return candidates

        val groqKey = SpotifyPrefsStore.getGroqApiKey(context)
        val geminiKey = SpotifyPrefsStore.getGeminiApiKey(context)
        if (groqKey.isBlank() && geminiKey.isBlank()) return candidates

        val t0 = System.currentTimeMillis()
        val slice = candidates.take(34)
        val listText = buildString {
            for ((idx, t) in slice.withIndex()) {
                val p = physics[t.id]
                val physTag = if (p != null) "|${p.tempo.toInt()}bpm E=${String.format(Locale.US, "%.2f", p.energy)}" else ""
                val alb = t.albumName.take(28).ifBlank { "-" }
                append(idx).append("|").append(t.name.take(34)).append("|").append(t.primaryArtistName.take(22)).append("|").append(alb).append(physTag).append("\n")
            }
        }

        val loved = SpotifyPrefsStore.getRecentLovedLabels(context, max = 3).joinToString("; ").ifBlank { "none" }
        val avoided = (SpotifyPrefsStore.getMutedArtists(context) + SpotifyPrefsStore.getCooledDownArtists(context))
            .distinct().take(4).joinToString(", ").ifBlank { "none" }
        val moodRule = moodPurityRuleFor(blueprint.wallpaperMood, isMorningSacred)

        val prompt = """
You are a sharp Indian & global music DJ curating a Spotify queue for a listener in Odisha, India.
Target: "${blueprint.rawQuery}" (intent=${blueprint.intent}, allowRemixes=${blueprint.allowRemixesMashups}, exclude=${blueprint.excludeTerms.joinToString(",")}).
MOOD CHARTER: $moodRule
LISTENER TASTE: recentLoved=[$loved] | recentSkips/avoid=[$avoided].
Candidates (index|Title|Artist|Album|BPM Energy):
$listText
TASK:
1. Ruthlessly DROP every off-vibe, wrong-genre, karaoke/cover, or rule-violating track (inspect Album carefully!).
2. Maximize artist & album variety (prefer <=1 track per compilation album) and balance classics + fresh new-gen voices.
3. Return up to 20 best indices in ideal DJ opener-first order (Track #1 = instant-hook 3-5 min favorite, no slow 10-min intro).
Return ONLY valid JSON: {"keep":[0,3,5,...]}
""".trimIndent()

        var usedTier = "Groq"
        var rawJson = if (groqKey.isNotBlank()) {
            callGroqJson(groqKey, SpotifyPrefsStore.getGroqModelId(context), prompt, timeoutMs = 850)
        } else null
        if (rawJson.isNullOrBlank() && geminiKey.isNotBlank()) {
            usedTier = "Gemini"
            rawJson = callGeminiJson(geminiKey, SpotifyPrefsStore.getGeminiModelId(context), prompt, timeoutMs = 900)
        }
        val dt = System.currentTimeMillis() - t0
        val presetTag = blueprint.wallpaperMood?.shortLabel ?: "Search"
        if (rawJson.isNullOrBlank()) {
            DriveDiagnosticsLog.record(context, "AI_CURATE", "tier=Skip preset=$presetTag in=${slice.size} dt=${dt}ms", channel = DiagChannel.BRAIN)
            return candidates
        }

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
            if (picked.size < 4) {
                DriveDiagnosticsLog.record(context, "AI_CURATE", "tier=${usedTier}_tooFew preset=$presetTag in=${slice.size} kept=${picked.size} dt=${dt}ms", channel = DiagChannel.BRAIN)
                return candidates
            }
            // BeatWall v31.4: NEVER re-inject tracks that Groq intentionally rejected!
            val dropped = (slice.size - picked.size).coerceAtLeast(0)
            DriveDiagnosticsLog.record(context, "AI_CURATE", "tier=$usedTier preset=$presetTag in=${slice.size} kept=${picked.size} dropped=$dropped dt=${dt}ms", channel = DiagChannel.BRAIN)
            picked
        } catch (_: Throwable) {
            candidates
        }
    }

    /**
     * BeatWall v31.4 — Universal Mood Discovery Planner (Pass 1) for ALL 16 moods.
     * - AUTO_PILOT runs live every roll via planAutoPilotDirective.
     * - All 15 Mood Orbs cache Gemini's fresh new-gen artist/theme queries for 45 minutes per (preset, microSlot)
     *   to protect free-tier quota and give instant repeat taps.
     */
    fun planMoodDirective(context: Context, preset: MoodPreset): AutoPilotAiDirective? {
        if (preset == MoodPreset.AUTO_PILOT) return planAutoPilotDirective(context)
        if (!SpotifyPrefsStore.isAiDjEnabled(context)) return null
        val geminiKey = SpotifyPrefsStore.getGeminiApiKey(context)
        val groqKey = SpotifyPrefsStore.getGroqApiKey(context)
        if (geminiKey.isBlank() && groqKey.isBlank()) return null

        val microSlot = MoodDialMatrix.detectMicroSlot(context)
        val cacheKey = "${preset.id}:${microSlot.name}"
        val nowMs = System.currentTimeMillis()
        val cached = moodDirectiveCache[cacheKey]
        if (cached != null && nowMs - cached.createdAtMs < MOOD_DIRECTIVE_CACHE_TTL_MS) {
            return cached.directive
        }

        val t0 = System.currentTimeMillis()
        val route = SpotifyPrefsStore.getRecentAudioRouteContext(context).ifBlank { "PHONE" }
        val loved = SpotifyPrefsStore.getRecentLovedLabels(context, max = 3).joinToString("; ").ifBlank { "Hindi, Odia, English" }
        val avoided = (SpotifyPrefsStore.getMutedArtists(context) + SpotifyPrefsStore.getCooledDownArtists(context))
            .distinct().take(4).joinToString(", ").ifBlank { "none" }
        val moodRule = moodPurityRuleFor(preset, isMorningSacred = (preset == MoodPreset.SACRED))

        val prompt = """
You are a personal Indian & global Spotify DJ for a listener in Odisha, India.
Mood Orb tapped: "${preset.label}" (${preset.name}) | Route: $route | Time: ${microSlot.shortLabel}.
MOOD CHARTER: $moodRule
LISTENER TASTE: recentLoved=[$loved] | avoid=[$avoided].
Generate 2 fresh, non-repetitive Spotify search queries for this mood emphasizing ~55% new-gen (2018-2026) & emerging artists + ~45% timeless classics (for GOLD_2000S stay strictly 2000-2014). Never suggest Sufi/Ghazal/Christmas/Gospel.
Return ONLY JSON: {"dj_badge":"short 3-word vibe","extra_queries":["query1","query2"],"target_energy":0.65,"target_bpm":110,"exclude":["term"]}
""".trimIndent()

        var usedTier = "Gemini"
        var rawJson = if (geminiKey.isNotBlank()) {
            callGeminiJson(geminiKey, SpotifyPrefsStore.getGeminiModelId(context), prompt, timeoutMs = 950)
        } else null
        if (rawJson.isNullOrBlank() && groqKey.isNotBlank()) {
            usedTier = "Groq"
            rawJson = callGroqJson(groqKey, SpotifyPrefsStore.getGroqModelId(context), prompt, timeoutMs = 850)
        }
        val dt = System.currentTimeMillis() - t0
        if (rawJson.isNullOrBlank()) return null

        return try {
            val o = parseSafeJsonObject(rawJson) ?: return null
            val badge = o.optString("dj_badge", "").trim().take(28)
            val queries = jsonStringList(o.optJSONArray("extra_queries")).take(2)
            if (queries.isEmpty()) return null
            val tE = if (o.has("target_energy") && !o.isNull("target_energy")) o.optDouble("target_energy", 0.6).toFloat().coerceIn(0.1f, 0.98f) else null
            val tBpm = if (o.has("target_bpm") && !o.isNull("target_bpm")) o.optDouble("target_bpm", 108.0).toFloat().coerceIn(60f, 170f) else null
            val ex = jsonStringList(o.optJSONArray("exclude")).take(4)
            val dir = AutoPilotAiDirective(
                djBadge = if (badge.isNotBlank()) badge else preset.shortLabel,
                extraQueries = queries,
                targetEnergy = tE,
                targetBpm = tBpm,
                excludeTerms = ex
            )
            moodDirectiveCache[cacheKey] = CachedMoodDirective(dir, nowMs)
            DriveDiagnosticsLog.record(context, "AI_MOOD_PLAN", "tier=$usedTier preset=${preset.shortLabel} q=${queries.size} dt=${dt}ms", channel = DiagChannel.BRAIN)
            dir
        } catch (_: Throwable) {
            null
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
CRITICAL MORNING SACRED LOCK (4:30 AM – 10:30 AM): Whenever sacredLocked=true, ALWAYS curate 100% genuine Hindu Sanatan Devotional songs (classic + 2018-2026 new-gen Odia Jagannath/Tarini/Samaleswari & pan-India bhajans, Stotram, Shakti Tandav) EVEN on Weekends and EVEN when audioRoute is CAR — NEVER pick romantic Odia/Hindi album songs, Bollywood/pop/party songs, or Christian/Christmas/Gospel/Sufi/Ghazal songs!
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
