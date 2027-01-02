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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class AutoPilotAiDirective(
    val djBadge: String,
    val extraQueries: List<String>,
    val targetEnergy: Float?,
    val targetBpm: Float?,
    val excludeTerms: List<String>
)

/**
 * BeatWall v31.5 — 5-Tier Zero-Collision Self-Healing Cloud AI DJ Brain.
 * - Waterfall: Gemini `gemini-3.5-flash-lite` -> `gemini-3.1-flash-lite` -> `gemini-3.8-flash`
 *   -> `gemini-3.6-flash` -> Groq `openai/gpt-oss-20b` (emergency Tier 5 only) -> Local Brain.
 * - Per-model health cooldowns: 429 = 15 min cooldown; 404/400 (decommissioned) = 24 hr skip.
 * - Zero quota collision with MedUkti (avoids Groq 120B/Qwen & Gemma 4 31B/26B).
 */
object AiDjBrain {

    private const val GEMINI_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val GROQ_CHAT_URL = "https://api.groq.com/openai/v1/chat/completions"
    private const val RATE_LIMIT_COOLDOWN_MS = 15L * 60L * 1000L
    private const val BAD_REQUEST_COOLDOWN_MS = 5L * 60L * 1000L
    private const val SINGLE_TIMEOUT_COOLDOWN_MS = 30L * 1000L
    private const val TIMEOUT_COOLDOWN_MS = 3L * 60L * 1000L
    private const val GEMINI_ENDPOINT_COOLDOWN_KEY = "gemini:__all__"
    private const val DECOMMISSIONED_COOLDOWN_MS = 24L * 60L * 60L * 1000L
    private val GEMINI_WATERFALL = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.1-flash-lite",
        "gemini-3.8-flash",
        "gemini-3.6-flash"
    )
    private val modelCooldownUntilMs = ConcurrentHashMap<String, Long>()
    @Volatile private var consecutiveGeminiTimeouts: Int = 0
    @Volatile private var lastGeminiError: String = ""
    @Volatile private var lastGroqError: String = ""

    fun clearCooldowns() {
        modelCooldownUntilMs.clear()
        consecutiveGeminiTimeouts = 0
        lastGeminiError = ""
        lastGroqError = ""
    }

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

        val aiRes = callAiWaterfall(context, prompt, geminiBudgetMs = 4_500, groqBudgetMs = 1_800)
        val jsonText = aiRes?.second
        val usedTier = aiRes?.first ?: "Local"
        if (jsonText.isNullOrBlank()) {
            DriveDiagnosticsLog.record(context, "AI_PLAN", "tier=Local_fallback q='${rawQuery.take(32)}' mode=${modeFilter.name}", channel = DiagChannel.BRAIN)
            return local
        }

        DriveDiagnosticsLog.record(context, "AI_PLAN", "tier=$usedTier q='${rawQuery.take(32)}' mode=${modeFilter.name}", channel = DiagChannel.BRAIN)
        return mergeCloudBlueprint(local, jsonText, usedTier)
    }

    /** BeatWall v31.4 — Mood-specific purity & era-balance charter injected into Universal AI Curator. */
    private fun moodPurityRuleFor(
        preset: MoodPreset?,
        isMorningSacred: Boolean,
        isMorningDutyCar: Boolean = false,
        activeSlot: MicroSlot? = null,
        isCarRoute: Boolean = false
    ): String {
        if (isMorningSacred && isMorningDutyCar && (preset == null || preset == MoodPreset.AUTO_PILOT)) {
            return "8 AM DUTY DRIVE VEDIC & SHAKTI (50% PURE VEDIC MANTRAS + 50% SHAKTI TANDAV): Keep ONLY intense, goosebump-inducing ancient Sanskrit & Hindu power tracks — 50% pure Vedic Mantras (Ravana Shiva Dhyan / Om Dim Dim, Shiv Tandav Stotram, Kalabhairava Ashtakam, Rudrashtakam, Ugram Veeram Narasimha, Mahishasura Mardini, Sri Rudram, Purusha Suktam — commanding baritone or unison male choir) + 50% high-energy Shakti Tandav (Agam Aggarwal, powerful Hanuman/Ganesh/Devi anthems). Track #1 OPENER MUST be a 100% pure fierce Vedic Sanskrit power stotram! DROP 108-times spa/sleep loops, slow temple bhajans, romantic/movie songs, and Christmas/Gospel/Sufi/Ghazal."
        }
        if (isMorningSacred && (preset == null || preset == MoodPreset.AUTO_PILOT || preset == MoodPreset.SACRED)) {
            return "STRICT MORNING SACRED LOCK: Keep ONLY genuine Hindu/Sanatan devotional bhajans, aartis, stotrams, mantras, or morning classical ragas (classic + 2018-2026 new-gen Odia Jagannath/Tarini/Samaleswari & pan-India bhakti). DROP EVERY romantic, movie, or Odia/Hindi pop album song EVEN IF sung by Namita Agrawal, Udit Narayan, Kumar Bapi, Humane Sagar, Anuradha Paudwal, or Jubin Nautiyal. DROP Christmas/Gospel/Sufi/Ghazal."
        }
        if (preset == MoodPreset.AUTO_PILOT) {
            when (activeSlot) {
                MicroSlot.EVENING_SAMBALPURI_5PM ->
                    return "5 PM SAMBALPURI PULSE PURITY: Keep ONLY authentic Western Odisha Sambalpuri dance/folk hits (~80%: Mantu Chhuria, Umakanta Barik, Jitendra Haripal, Shantanu Sahu, Rukshana, Rangabati, Dalkhai) & upbeat Odia hits (~20%). Track #1 OPENER MUST be a real high-energy Sambalpuri hit! Ruthlessly DROP ALL Hindi/Bollywood songs, Marathi/Punjabi/South tracks, devotional/Shiva bhajans (e.g. Bolo Har Har Har), and non-Odisha leaks!"
                MicroSlot.POST_DINNER_UNPLUGGED ->
                    return "POST-DINNER UNPLUGGED PURITY: Keep ONLY soulful acoustic, unplugged, and soft Hindi/Odia melodies. DROP loud EDM/club remixes, aggressive rock, and devotional chants."
                MicroSlot.DEEP_NIGHT_SLEEP, MicroSlot.LATE_EVENING_CALM -> if (!isCarRoute) {
                    return "NIGHT CALM / SLEEP SANCTUARY PURITY: Keep ONLY genuinely soothing, gentle acoustic, flute, piano, or soft calm tracks. DROP loud beats, aggressive rap/EDM, and jolting vocals."
                }
                else -> {}
            }
        }
        return when (preset) {
            MoodPreset.SACRED -> "TEMPLE BHAKTI PURITY: Keep ONLY serene, soulful devotional bhajans, aartis, stotrams, and chants (45% classics + 55% new-gen 2018-2026 Odia & pan-India). DROP all romantic/movie album songs (even by dual-genre singers) and DROP aggressive rock/rap."
            MoodPreset.SHAKTI_TANDAV -> "SHAKTI TANDAV PURITY: Keep ONLY fierce, goosebump, orchestral/rock/percussive Hindu power devotional stotrams & anthems (Shiv, Hanuman, Ganesh, Devi, Narasimha, Ram). DROP slow sleepy chants, romantic/movie songs, and non-devotional rock."
            MoodPreset.VEDIC_MANTRAS -> "PURE VEDIC MANTRAS PURITY (70% FIERCE SANSKRIT STOTRAMS + 30% UNISON MALE VEDIC SUKTAS): Keep ONLY commanding baritone, deep unison male Vedic choir, or intense damru/orchestral ancient Sanskrit renditions (Ravana Shiva Dhyan / Om Dim Dim, Shiv Tandav Stotram, Kalabhairava Ashtakam, Rudrashtakam, Ugram Veeram Narasimha, Mahishasura Mardini, Narasimha Kavacham, Batuk Bhairav, Argala Stotram, Aditya Hridaya, Sri Rudram Namakam-Chamakam, Purusha/Narayana/Durga Suktam, Mantra Pushpam). Track #1 OPENER MUST be a fierce goosebump Sanskrit power stotram! Ruthlessly DROP 108-times monotone loops, 432Hz/528Hz/chakra/healing/sleep/meditation/relaxing/lofi/slowed/reverb/trance/ambient tracks, soft temple bhajans, and ALL Hindi/Bollywood/Odia film or pop-devotional songs."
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
            MoodPreset.CLASSICAL -> "CLASSICAL PURITY: Keep ONLY energetic/virtuosic Western orchestral masterpieces (Rimsky-Korsakov Scheherazade/Festival at Baghdad, Vivaldi Four Seasons, Mozart Turkish March, Brahms Hungarian Dance No. 5, Rossini William Tell, Beethoven 5th, Tchaikovsky, Carl Orff, Bizet) or crisp Indian ragas (Raag Bhairav, Ahir Bhairav, Desh, Pahadi, Yaman, flute/sitar/santoor/Odissi). DROP sleepy solo piano (Chopin/Debussy/Einaudi), church choirs, and movie item songs."
            MoodPreset.SOOTHING -> "NIGHT CALM PURITY: Keep ONLY genuinely sleep-safe ambient, nature sounds, soft piano, rain, and gentle instrumental calm. DROP jolting vocals, heavy beats, and breakup pop."
            MoodPreset.AUTO_PILOT -> "BEATFLOW ADAPTIVE: Match the exact time-slot DNA and route; honor the listener's Energy-First multi-language charter (no slow/sad ballads in daytime/evening); blend classics + fresh 2018-2026 voices; drop off-vibe leaks, karaoke, and Sufi/Ghazal/Christmas."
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
        isMorningSacred: Boolean = false,
        saveNote: Boolean = true,
        isCustomSearch: Boolean = false,
        overrideMicroSlot: MicroSlot? = null,
        onNote: ((String) -> Unit)? = null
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
        val curSlotAi = overrideMicroSlot ?: MoodDialMatrix.detectMicroSlot(context)
        val isCarAi = SpotifyPrefsStore.getRecentAudioRouteContext(context) == "CAR"
        val isMorningDutyCar = curSlotAi == MicroSlot.MORNING_SHAKTI_8AM && isCarAi
        val highEnergyBias = SpotifyPrefsStore.isHighEnergyBiasEnabled(context)
        val skipBoost = SpotifyPrefsStore.getSessionEnergyBoost(context)
        val moodRule = moodPurityRuleFor(blueprint.wallpaperMood, isMorningSacred, isMorningDutyCar, curSlotAi, isCarAi)
        val isSleepLike = blueprint.wallpaperMood == MoodPreset.SOOTHING || blueprint.wallpaperMood == MoodPreset.UNPLUGGED ||
            (curSlotAi == MicroSlot.DEEP_NIGHT_SLEEP && !isCarAi && blueprint.wallpaperMood == MoodPreset.AUTO_PILOT)
        val energyCharter = if (highEnergyBias && !isSleepLike) {
            val boostNote = if (skipBoost > 0f) " USER SKIPPED SLOW TRACKS — RAISE ENERGY FLOOR EVEN HIGHER!" else ""
            if (isMorningSacred) {
                "ENERGY-FIRST MORNING CHARTER: Listener wants ENERGETIC devotional/bhajans/stotrams (zero sleepy slow temple loops) + occasional crisp Raag Bhairav.$boostNote"
            } else if (blueprint.wallpaperMood == MoodPreset.CLASSICAL) {
                "ENERGY-FIRST CLASSICAL CHARTER: Listener loves lively Western orchestral masterpieces & crisp Indian ragas — DROP sleepy solo piano and slow adagio/nocturne tracks.$boostNote"
            } else {
                "ENERGY-FIRST WORK/STUDY/DRIVE CHARTER: Listener works/studies to HIGH-ENERGY multi-language music (Hindi, English, South, New + Iconic nostalgic Odia, Sambalpuri). RUTHLESSLY DROP slow/sleepy/sad romantic ballads, unplugged, lo-fi, or low-energy tracks (prefer E>=0.58, BPM>=100).$boostNote"
            }
        } else {
            "Standard energy balance."
        }

        val prompt = """
You are a sharp Indian & global music DJ curating a Spotify queue for a listener in Odisha, India.
Target: "${blueprint.rawQuery}" (intent=${blueprint.intent}, allowRemixes=${blueprint.allowRemixesMashups}, exclude=${blueprint.excludeTerms.joinToString(",")}).
MOOD CHARTER: $moodRule
$energyCharter
LISTENER TASTE: recentLoved=[$loved] | recentSkips/avoid=[$avoided].
Candidates (index|Title|Artist|Album|BPM Energy):
$listText
TASK:
1. Ruthlessly DROP every off-vibe, wrong-genre, karaoke/cover, or rule-violating track (inspect Album carefully!). For Odia, Sambalpuri, devotional, classical, or specific-artist/song queries, keep all authentic regional or requested-artist matches even if album names are generic—only drop clear karaoke, covers, or unrelated languages.
2. Maximize artist & album variety (prefer <=1 track per compilation album) and balance classics + fresh new-gen voices.
3. Return up to 20 best indices in ideal DJ opener-first order (Track #1 = instant-hook 3-5 min favorite, no slow 10-min intro) plus a crisp 1-line "reason" (<= 65 chars).
Return ONLY valid JSON: {"keep":[0,3,5,...],"reason":"short 1-line DJ note"}
""".trimIndent()

        val aiRes = callAiWaterfall(context, prompt, geminiBudgetMs = 5_500, groqBudgetMs = 2_200)
        val usedTier = aiRes?.first ?: "Skip"
        val rawJson = aiRes?.second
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
                if (isCustomSearch && picked.isNotEmpty()) {
                    val dropped = (slice.size - picked.size).coerceAtLeast(0)
                    val aiNote = obj.optString("reason", "").trim().take(120)
                        .ifBlank { "Kept ${picked.size} exact match${if (picked.size == 1) "" else "es"} · dropped $dropped off-vibe ($usedTier)" }
                    onNote?.invoke(aiNote)
                    if (saveNote) {
                        SpotifyPrefsStore.setLastAiCurateReason(context, presetTag, aiNote)
                    }
                    DriveDiagnosticsLog.record(context, "AI_CURATE", "tier=${usedTier}_exact preset=$presetTag in=${slice.size} kept=${picked.size} dropped=$dropped dt=${dt}ms", channel = DiagChannel.BRAIN)
                    return picked
                }
                DriveDiagnosticsLog.record(context, "AI_CURATE", "tier=${usedTier}_tooFew preset=$presetTag in=${slice.size} kept=${picked.size} dt=${dt}ms", channel = DiagChannel.BRAIN)
                return candidates
            }
            // BeatWall v31.5: NEVER re-inject AI-rejected tracks; persist 1-line AI DJ Note!
            val dropped = (slice.size - picked.size).coerceAtLeast(0)
            val aiNote = obj.optString("reason", "").trim().take(120)
                .ifBlank { "Kept ${picked.size} tracks · dropped $dropped off-vibe ($usedTier)" }
            onNote?.invoke(aiNote)
            if (saveNote) {
                SpotifyPrefsStore.setLastAiCurateReason(context, presetTag, aiNote)
            }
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
    fun planMoodDirective(context: Context, preset: MoodPreset, overrideMicroSlot: MicroSlot? = null): AutoPilotAiDirective? {
        if (preset == MoodPreset.AUTO_PILOT) return planAutoPilotDirective(context, overrideMicroSlot)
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

        val aiRes = callAiWaterfall(context, prompt, geminiBudgetMs = 4_500, groqBudgetMs = 1_800)
        val usedTier = aiRes?.first ?: "Skip"
        val rawJson = aiRes?.second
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
    fun planAutoPilotDirective(context: Context, overrideMicroSlot: MicroSlot? = null): AutoPilotAiDirective? {
        if (!SpotifyPrefsStore.isAiDjEnabled(context)) return null
        val geminiKey = SpotifyPrefsStore.getGeminiApiKey(context)
        val groqKey = SpotifyPrefsStore.getGroqApiKey(context)
        if (geminiKey.isBlank() && groqKey.isBlank()) return null

        val t0 = System.currentTimeMillis()
        val microSlot = overrideMicroSlot ?: MoodDialMatrix.detectMicroSlot(context)
        val timeWin = microSlot.shortLabel
        val dow = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_WEEK)
        val dayType = if (dow == java.util.Calendar.SATURDAY || dow == java.util.Calendar.SUNDAY) "Weekend" else "Weekday"
        val route = SpotifyPrefsStore.getRecentAudioRouteContext(context).ifBlank { "PHONE" }
        val highEnergy = SpotifyPrefsStore.isHighEnergyBiasEnabled(context)
        val skipBoost = SpotifyPrefsStore.getSessionEnergyBoost(context)
        val loved = SpotifyPrefsStore.getRecentLovedLabels(context, max = 3).joinToString("; ").ifBlank { "Hindi, Odia, English" }
        val skipped = SpotifyPrefsStore.getMutedArtists(context).take(3).joinToString(", ").ifBlank { "none" }
        val energyRule = if (highEnergy && microSlot != MicroSlot.DEEP_NIGHT_SLEEP) {
            val minE = String.format(Locale.US, "%.2f", (0.66f + skipBoost).coerceAtMost(0.86f))
            "UNIVERSAL HIGH-ENERGY CHARTER (ON): Listener works/studies to HIGH-ENERGY multi-language music (Hindi, English, South Indian, New + Iconic nostalgic Odia like Nabama Sreni Jhia, Sambalpuri) plus occasional energetic Western orchestral (Scheherazade/Festival at Baghdad, Vivaldi Four Seasons, Mozart Turkish March) or crisp Raag Bhairav in morning. NEVER suggest slow/sad romantic ballads, unplugged, lo-fi, or sleepy chill during 10:30 AM – 11:15 PM! Set target_energy >= $minE and target_bpm >= 106. Slow/ambient/nature is STRICTLY for DEEP_NIGHT_SLEEP (11:15 PM+)."
        } else {
            "Energy Mode: Balanced circadian pacing."
        }

        val prompt = """
You are a personal Indian & global Spotify DJ for a listener in Odisha, India (loves energetic Hindi, Odia, Sambalpuri, South Indian, English, energetic Western Classical, crisp Indian Ragas, Energetic Devotional; NO Sufi/Ghazal/Urdu).
Context: microSlot=${microSlot.name} ($timeWin), day=$dayType, audioRoute=$route, sacredLocked=${microSlot.isSacredLocked}, highEnergyBias=$highEnergy, recentLoved=[$loved], avoid=[$skipped].
$energyRule
CRITICAL MORNING SACRED LOCK (4:30 AM – 10:30 AM): Whenever sacredLocked=true, ALWAYS curate 100% ENERGETIC Hindu Sanatan Devotional songs (upbeat Odia Jagannath/Tarini/Samaleswari & pan-India bhajans, Stotram, Shakti Tandav + occasional crisp Raag Bhairav) EVEN on Weekends and EVEN on CAR/BUDS — ZERO sleepy temple loops, NEVER romantic/Bollywood/pop/party or Christian/Gospel/Sufi/Ghazal!
8 AM DUTY DRIVE RULE: When microSlot=MORNING_SHAKTI_8AM and audioRoute=CAR (7:30-9:30 AM), ALWAYS curate 50% pure ancient Vedic Mantras (Ravana Shiva Dhyan / Om Dim Dim, Shiv Tandav Stotram, Kalabhairava Ashtakam, Rudrashtakam, Ugram Veeram Narasimha, Mahishasura Mardini, Sri Rudram, Purusha Suktam — commanding baritone/unison male choir) + 50% fierce high-energy Shakti Tandav (Agam Aggarwal, powerful Hanuman/Ganesh/Devi anthems) with target_energy=0.78..0.90 and target_bpm=112..136!
DAILY COMMUTE ANCHORS: ~1 PM = upbeat 2000s Gold/Odia/Hindi; ~5 PM (EVENING_SAMBALPURI_5PM) = STRICTLY authentic Sambalpuri & upbeat Odia queries ONLY (Mantu Chhuria, Umakanta Barik, Jitendra Haripal, Rangabati, Sambalpuri dance — NEVER Hindi/Bollywood or devotional queries!); ~8 PM = upbeat Long Drive/2000s/Hindi/English; Late Night in CAR = alert upbeat highway cruise (never sleepy lullabies).
Create a fresh, non-repetitive DJ set angle right now.
Return ONLY JSON: {"dj_badge":"short 3-word label","extra_queries":["query1","query2"],"target_energy":0.72,"target_bpm":114,"exclude":["term"]}
""".trimIndent()

        val aiRes = callAiWaterfall(context, prompt, geminiBudgetMs = 4_500, groqBudgetMs = 1_800)
        val usedTier = aiRes?.first ?: "Skip"
        val rawJson = aiRes?.second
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
            DriveDiagnosticsLog.record(context, "AI_MOOD_PLAN", "tier=$usedTier preset=BeatFlow q=${queries.size} dt=${dt}ms", channel = DiagChannel.BRAIN)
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
        modelCooldownUntilMs.clear()
        val parts = ArrayList<String>(3)
        val gKey = SpotifyPrefsStore.getGeminiApiKey(context)
        val gModel = SpotifyPrefsStore.getGeminiModelId(context)
        if (gKey.isNotBlank()) {
            val res = callGeminiWaterfall(gKey, gModel, "Return JSON {\"ok\":true}", totalBudgetMs = 8_000, isHealthTest = true)
            if (res != null) {
                parts.add("Gemini (${res.first}) ✓")
            } else {
                val errTag = lastGeminiError.take(42).ifBlank { "no reply" }
                parts.add("Gemini ($gModel) ✕ [$errTag]")
            }
        } else {
            parts.add("Gemini: not set")
        }

        val qKey = SpotifyPrefsStore.getGroqApiKey(context)
        val qModel = SpotifyPrefsStore.getGroqModelId(context)
        if (qKey.isNotBlank()) {
            lastGroqError = ""
            val res = callGroqJson(qKey, qModel, "Return JSON {\"ok\":true}", timeoutMs = 3_500)
            if (!res.isNullOrBlank()) {
                parts.add("Groq ($qModel) ✓")
            } else {
                val errTag = lastGroqError.take(42).ifBlank { "no reply" }
                parts.add("Groq ($qModel) ✕ [$errTag]")
            }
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
- wallpaper_mood must be one of: ENERGETIC, DJ_EDM, UNPLUGGED, HINDI, ODIA, SAMBALPURI, SOUTH_FOLK, ENGLISH, GOLD_2000S, SACRED, CLASSICAL, SOOTHING, SHAKTI_TANDAV, VEDIC_MANTRAS, MONSOON_DRIVE, MASHUPS, AUTO_PILOT.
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

    private fun isModelCooledDown(key: String): Boolean {
        val until = modelCooldownUntilMs[key] ?: return false
        return System.currentTimeMillis() < until
    }

    private fun coolDownModel(key: String, durationMs: Long) {
        modelCooldownUntilMs[key] = System.currentTimeMillis() + durationMs
    }

    private val hedgeExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "BeatWall-AiHedge").apply { isDaemon = true }
    }

    /**
     * BeatWall v31.9.3 — 1.8s Hedged AI Race + 5-Tier Zero-Collision Waterfall:
     * - Fires Gemini first. If Gemini replies within 1,800ms, returns immediately (zero Groq tokens).
     * - If Gemini hasn't replied by 1,800ms (cold timeout / 503 stall), launches Groq in parallel
     *   and takes whichever valid non-blank JSON response finishes first!
     */
    private fun callAiWaterfall(
        context: Context,
        prompt: String,
        geminiBudgetMs: Int,
        groqBudgetMs: Int
    ): Pair<String, String>? {
        val geminiKey = SpotifyPrefsStore.getGeminiApiKey(context)
        val groqKey = SpotifyPrefsStore.getGroqApiKey(context)
        val preferred = SpotifyPrefsStore.getGeminiModelId(context)
        val qModel = SpotifyPrefsStore.getGroqModelId(context)

        if (geminiKey.isBlank()) {
            if (groqKey.isBlank()) return null
            val qRes = callGroqJson(groqKey, qModel, prompt, timeoutMs = groqBudgetMs)
            if (!qRes.isNullOrBlank()) return "Groq:$qModel" to qRes
            if (lastGroqError.isNotBlank()) {
                DriveDiagnosticsLog.record(context, "AI_ERR", "groq_fail err=${lastGroqError.take(90)}", channel = DiagChannel.BRAIN)
            }
            return null
        }

        if (groqKey.isBlank()) {
            val gemRes = callGeminiWaterfall(geminiKey, preferred, prompt, totalBudgetMs = geminiBudgetMs)
            if (gemRes != null) return gemRes
            if (lastGeminiError.isNotBlank()) {
                DriveDiagnosticsLog.record(context, "AI_ERR", "gemini_fail err=${lastGeminiError.take(90)}", channel = DiagChannel.BRAIN)
            }
            return null
        }

        // Both keys available -> 1.8s Hedged Race
        val winner = AtomicReference<Pair<String, String>?>(null)
        val firstDone = CountDownLatch(1)
        val gemDone = CountDownLatch(1)

        hedgeExecutor.execute {
            try {
                val res = callGeminiWaterfall(geminiKey, preferred, prompt, totalBudgetMs = geminiBudgetMs)
                if (res != null && winner.compareAndSet(null, res)) {
                    firstDone.countDown()
                }
            } catch (_: Throwable) {
            } finally {
                gemDone.countDown()
            }
        }

        // Give Gemini a 1,800ms head start
        val hedgeDelayMs = minOf(1_800L, geminiBudgetMs.toLong())
        if (gemDone.await(hedgeDelayMs, TimeUnit.MILLISECONDS)) {
            winner.get()?.let { return it }
            // Gemini failed fast -> fire Groq immediately
            if (lastGeminiError.isNotBlank()) {
                DriveDiagnosticsLog.record(context, "AI_ERR", "gemini_fail err=${lastGeminiError.take(90)}", channel = DiagChannel.BRAIN)
            }
            val qRes = callGroqJson(groqKey, qModel, prompt, timeoutMs = groqBudgetMs)
            if (!qRes.isNullOrBlank()) return "Groq:$qModel" to qRes
            if (lastGroqError.isNotBlank()) {
                DriveDiagnosticsLog.record(context, "AI_ERR", "groq_fail err=${lastGroqError.take(90)}", channel = DiagChannel.BRAIN)
            }
            return null
        }

        // Gemini still pending after 1.8s -> fire Groq in parallel and race!
        val groqDone = CountDownLatch(1)
        hedgeExecutor.execute {
            try {
                val qRes = callGroqJson(groqKey, qModel, prompt, timeoutMs = groqBudgetMs)
                if (!qRes.isNullOrBlank() && winner.compareAndSet(null, "Groq-Hedge:$qModel" to qRes)) {
                    firstDone.countDown()
                }
            } catch (_: Throwable) {
            } finally {
                groqDone.countDown()
            }
        }

        val maxWaitMs = maxOf(geminiBudgetMs - hedgeDelayMs, groqBudgetMs.toLong()).coerceAtLeast(1_500L)
        firstDone.await(maxWaitMs, TimeUnit.MILLISECONDS)
        winner.get()?.let { return it }

        // Ensure both finished if neither won yet
        groqDone.await(300L, TimeUnit.MILLISECONDS)
        winner.get()?.let { return it }
        if (lastGeminiError.isNotBlank()) {
            DriveDiagnosticsLog.record(context, "AI_ERR", "gemini_fail err=${lastGeminiError.take(90)}", channel = DiagChannel.BRAIN)
        }
        if (lastGroqError.isNotBlank()) {
            DriveDiagnosticsLog.record(context, "AI_ERR", "groq_fail err=${lastGroqError.take(90)}", channel = DiagChannel.BRAIN)
        }
        return null
    }

    private fun callGeminiWaterfall(
        apiKey: String,
        preferredModel: String,
        prompt: String,
        totalBudgetMs: Int,
        isHealthTest: Boolean = false
    ): Pair<String, String>? {
        lastGeminiError = ""
        val ordered = (listOf(preferredModel.trim()) + GEMINI_WATERFALL)
            .filter { it.isNotBlank() }
            .distinct()
        if (!isHealthTest && isModelCooledDown(GEMINI_ENDPOINT_COOLDOWN_KEY)) return null
        val deadline = System.currentTimeMillis() + totalBudgetMs
        val perAttemptCap = if (isHealthTest) 4_000 else 3_800
        for (model in ordered) {
            if (!isHealthTest && isModelCooledDown(GEMINI_ENDPOINT_COOLDOWN_KEY)) break
            if (isModelCooledDown("gemini:$model")) continue
            val remaining = (deadline - System.currentTimeMillis()).toInt()
            if (remaining < 250) break
            val attemptTimeout = minOf(remaining, perAttemptCap)
            val res = callGeminiJson(apiKey, model, prompt, timeoutMs = attemptTimeout, isHealthTest = isHealthTest)
            if (!res.isNullOrBlank()) return model to res
        }
        return null
    }

    private fun extractGeminiAnswerText(body: String): String? {
        val root = JSONObject(body)
        val parts = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return null
        var fallback: String? = null
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val txt = part.optString("text", "").trim()
            if (txt.isBlank()) continue
            if (!part.optBoolean("thought", false)) {
                return txt
            }
            fallback = txt
        }
        return fallback
    }

    private fun callGeminiJson(
        apiKey: String,
        modelId: String,
        prompt: String,
        timeoutMs: Int,
        isHealthTest: Boolean = false
    ): String? {
        val cleanModel = modelId.trim().ifBlank { SpotifyPrefsStore.DEFAULT_GEMINI_MODEL }
        val healthKey = "gemini:$cleanModel"
        if (isModelCooledDown(healthKey)) return null
        val urlStr = "$GEMINI_BASE/${URLEncoder.encode(cleanModel, "UTF-8")}:generateContent"
        return try {
            val payload = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                ))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.25)
                    put("maxOutputTokens", 1024)
                    put("responseMimeType", "application/json")
                    if (cleanModel.startsWith("gemini-3", ignoreCase = true)) {
                        put("thinkingConfig", JSONObject().put("thinkingLevel", "MINIMAL"))
                    }
                })
            }
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = minOf(timeoutMs, 2_000)
                readTimeout = timeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", apiKey.trim())
            }
            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = conn.responseCode
                when (code) {
                    429 -> coolDownModel(healthKey, RATE_LIMIT_COOLDOWN_MS)
                    404 -> coolDownModel(healthKey, DECOMMISSIONED_COOLDOWN_MS)
                    400 -> coolDownModel(healthKey, BAD_REQUEST_COOLDOWN_MS)
                }
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val text = extractGeminiAnswerText(body)
                    if (text.isNullOrBlank()) {
                        lastGeminiError = "$cleanModel:empty_parts"
                    } else {
                        consecutiveGeminiTimeouts = 0
                    }
                    text?.takeIf { it.isNotBlank() }
                } else {
                    val errSnippet = try {
                        val rawErr = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                        val errObj = JSONObject(rawErr).optJSONObject("error")
                        val status = errObj?.optString("status", "").orEmpty()
                        val msg = errObj?.optString("message", "").orEmpty().take(36)
                        if (status.isNotBlank()) status else msg
                    } catch (_: Throwable) { "" }
                    lastGeminiError = if (errSnippet.isNotBlank()) "HTTP $code $errSnippet" else "HTTP $code ($cleanModel)"
                    null
                }
            } finally {
                try { conn.disconnect() } catch (_: Throwable) {}
            }
        } catch (t: Throwable) {
            if (!isHealthTest && (t is java.net.SocketTimeoutException || t is java.net.ConnectException)) {
                val streak = consecutiveGeminiTimeouts + 1
                consecutiveGeminiTimeouts = streak
                if (streak >= 2) {
                    coolDownModel(healthKey, TIMEOUT_COOLDOWN_MS)
                    coolDownModel(GEMINI_ENDPOINT_COOLDOWN_KEY, TIMEOUT_COOLDOWN_MS)
                } else {
                    coolDownModel(healthKey, SINGLE_TIMEOUT_COOLDOWN_MS)
                }
            }
            val tag = t.javaClass.simpleName.replace("Exception", "")
            lastGeminiError = "$tag ($cleanModel)"
            null
        }
    }

    private fun callGroqJson(apiKey: String, modelId: String, prompt: String, timeoutMs: Int): String? {
        lastGroqError = ""
        val cleanModel = modelId.trim().ifBlank { SpotifyPrefsStore.DEFAULT_GROQ_MODEL }
        val healthKey = "groq:$cleanModel"
        if (isModelCooledDown(healthKey)) {
            lastGroqError = "cooldown ($cleanModel)"
            return null
        }
        return try {
            val payload = JSONObject().apply {
                put("model", cleanModel)
                put("temperature", 0.2)
                put("max_completion_tokens", 1200)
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
                connectTimeout = minOf(timeoutMs, 1_000)
                readTimeout = timeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = conn.responseCode
                when (code) {
                    429 -> coolDownModel(healthKey, RATE_LIMIT_COOLDOWN_MS)
                    404 -> coolDownModel(healthKey, DECOMMISSIONED_COOLDOWN_MS)
                }
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val root = JSONObject(body)
                    val text = root.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content", "")
                        ?.trim()
                    if (text.isNullOrBlank()) {
                        lastGroqError = "$cleanModel:empty_choices"
                    }
                    text?.takeIf { it.isNotBlank() }
                } else {
                    val errSnippet = try {
                        val rawErr = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                        val errObj = JSONObject(rawErr).optJSONObject("error")
                        val type = errObj?.optString("type", "").orEmpty()
                        val msg = errObj?.optString("message", "").orEmpty().take(36)
                        if (type.isNotBlank()) type else msg
                    } catch (_: Throwable) { "" }
                    lastGroqError = if (errSnippet.isNotBlank()) "HTTP $code $errSnippet" else "HTTP $code ($cleanModel)"
                    null
                }
            } finally {
                try { conn.disconnect() } catch (_: Throwable) {}
            }
        } catch (t: Throwable) {
            val tag = t.javaClass.simpleName.replace("Exception", "")
            lastGroqError = "$tag ($cleanModel)"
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
