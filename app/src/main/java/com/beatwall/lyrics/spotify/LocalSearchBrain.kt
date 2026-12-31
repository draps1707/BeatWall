package com.beatwall.lyrics.spotify

import android.content.Context
import java.util.Locale

enum class SearchModeFilter(val id: String, val label: String) {
    AUTO("auto", "Auto"),
    SONG("song", "Song"),
    ARTIST("artist", "Artist"),
    ALBUM("album", "Album"),
    PLAYLIST("playlist", "Playlist");

    companion object {
        fun fromId(id: String?): SearchModeFilter =
            values().firstOrNull { it.id.equals(id, ignoreCase = true) } ?: AUTO
    }
}

enum class DjArcMode(val id: String) {
    BUILD_PEAK("BUILD_PEAK"),
    CRUISE("CRUISE"),
    WIND_DOWN("WIND_DOWN"),
    TWO_ACT("TWO_ACT");

    companion object {
        fun fromId(id: String?): DjArcMode =
            values().firstOrNull { it.id.equals(id, ignoreCase = true) } ?: CRUISE
    }
}

data class DjSearchBlueprint(
    val rawQuery: String,
    val cleanQuery: String,
    val intent: String,
    val spotifyOperatorQueries: List<String>,
    val spotifyBroadQueries: List<String>,
    val ytMusicQuery: String,
    val allowRemixesMashups: Boolean,
    val excludeTerms: List<String>,
    val minEnergy: Float? = null,
    val maxEnergy: Float? = null,
    val targetEnergy: Float? = null,
    val targetBpm: Float? = null,
    val arcMode: DjArcMode = DjArcMode.CRUISE,
    val wallpaperMood: MoodPreset? = null,
    val djBadge: String,
    val needsGroqPass2: Boolean = true,
    val sourceTier: String = "Local",
    val seedFromNowPlaying: Boolean = false
)

/**
 * BeatWall v30.0 — Tier 1 On-Device Offline Micro-Brain (< 5 ms, 0 MB bloat, 100% offline).
 * Performs intent & operator classification, negative-constraint extraction, era/context/regional
 * vibe mapping, and local Loved/Cached-Queue vault recall before or without any cloud AI call.
 */
object LocalSearchBrain {

    private val NEGATIVE_REGEX = Regex(
        """\b(?:no|without|not|skip|minus|except|avoid)\s+([a-z0-9]+(?:\s+[a-z0-9]+)?)""",
        RegexOption.IGNORE_CASE
    )

    private val ERA_RANGES = listOf(
        Regex("""\b(19)?60s\b""", RegexOption.IGNORE_CASE) to "1960-1969",
        Regex("""\b(19)?70s\b""", RegexOption.IGNORE_CASE) to "1970-1979",
        Regex("""\b(19)?80s\b""", RegexOption.IGNORE_CASE) to "1980-1989",
        Regex("""\b(19)?90s\b""", RegexOption.IGNORE_CASE) to "1990-1999",
        Regex("""\b2000s\b""", RegexOption.IGNORE_CASE) to "2000-2009",
        Regex("""\b2010s\b""", RegexOption.IGNORE_CASE) to "2010-2019",
        Regex("""\b2020s\b""", RegexOption.IGNORE_CASE) to "2020-2026",
        Regex("""\b(latest|brand new|new releases?)\b""", RegexOption.IGNORE_CASE) to "2025-2026"
    )

    private val RELATIVE_UPBEAT = setOf("more upbeat", "more energetic", "faster", "pump it up", "higher energy", "more hype")
    private val RELATIVE_CALM = setOf("slow it down", "slower", "calmer", "more soothing", "less loud", "chill it down", "softer")
    private val RELATIVE_SIMILAR = setOf("similar to this", "like this", "more like this", "same vibe", "this vibe")

    private val INDIAN_SPELLING_FIXES: List<Pair<Regex, String>> = listOf(
        Regex("""\bshreya\s+ghosal\b""", RegexOption.IGNORE_CASE) to "shreya ghoshal",
        Regex("""\ba\.?\s*r\.?\s*rehman\b""", RegexOption.IGNORE_CASE) to "a.r. rahman",
        Regex("""\bemran\s+hashmi\b""", RegexOption.IGNORE_CASE) to "emraan hashmi",
        Regex("""\bbabushan\b""", RegexOption.IGNORE_CASE) to "babushaan",
        Regex("""\bhuman\s+sagar\b""", RegexOption.IGNORE_CASE) to "humane sagar",
        Regex("""\bsambalpuria\b""", RegexOption.IGNORE_CASE) to "sambalpuri",
        Regex("""\bhanuman\s+chalisha\b""", RegexOption.IGNORE_CASE) to "hanuman chalisa",
        Regex("""\barijit\s+sing\b""", RegexOption.IGNORE_CASE) to "arijit singh",
        Regex("""\bkishor\s+kumar\b""", RegexOption.IGNORE_CASE) to "kishore kumar",
        Regex("""\bshankar\s+ehsan\s+loy\b""", RegexOption.IGNORE_CASE) to "shankar ehsaan loy",
        Regex("""\bsonu\s+nigham\b""", RegexOption.IGNORE_CASE) to "sonu nigam",
        Regex("""\bakshay\s+mohanty\b""", RegexOption.IGNORE_CASE) to "akshaya mohanty",
        Regex("""\bmohd\.?\s+rafi\b""", RegexOption.IGNORE_CASE) to "mohammed rafi",
        Regex("""\bbadsah\b""", RegexOption.IGNORE_CASE) to "badshah"
    )

    /** BeatWall v31.1 — Fixes common Indian/Odia/Hinglish dictation & typing slips before Spotify search. */
    fun normalizeIndianSearchQuery(raw: String): String {
        var out = raw.trim()
        for ((rx, repl) in INDIAN_SPELLING_FIXES) {
            out = rx.replace(out, repl)
        }
        return out.replace(Regex("""\s+"""), " ").trim()
    }

    fun analyze(
        context: Context,
        rawQuery: String,
        modeFilter: SearchModeFilter = SearchModeFilter.AUTO,
        nowTitle: String? = null,
        nowArtist: String? = null
    ): DjSearchBlueprint {
        val trimmed = normalizeIndianSearchQuery(rawQuery)
        val lowFull = trimmed.lowercase(Locale.US)

        // 1. Extract negative constraints ("no remix", "without sad", "not slow", "skip aarti")
        val extractedExcludes = LinkedHashSet<String>()
        var strippedQuery = trimmed
        NEGATIVE_REGEX.findAll(trimmed).forEach { m ->
            val phrase = m.groupValues.getOrNull(1)?.trim()?.lowercase(Locale.US).orEmpty()
            if (phrase.isNotBlank()) {
                val words = phrase.split(Regex("""\s+""")).filter { it.length >= 2 }
                val first = words.firstOrNull().orEmpty()
                if (first.isNotBlank() && first !in setOf("songs", "music", "tracks", "only", "please")) {
                    extractedExcludes.add(first)
                }
                if (words.size >= 2 && words[1] !in setOf("songs", "music", "tracks", "please", "vibe")) {
                    extractedExcludes.add("${words[0]} ${words[1]}")
                }
            }
        }
        if (extractedExcludes.isNotEmpty()) {
            strippedQuery = NEGATIVE_REGEX.replace(trimmed, " ")
                .replace(Regex("""[,;]+\s*$"""), "")
                .replace(Regex("""\s+"""), " ")
                .trim()
        }
        val cleanQ = strippedQuery.ifBlank { trimmed }
        val low = cleanQ.lowercase(Locale.US)
        val tokens = low.split(Regex("""[^a-z0-9]+""")).filter { it.length >= 2 }

        // 2. Detect relative DJ commands referencing what is currently playing
        val isRelUpbeat = RELATIVE_UPBEAT.any { low.contains(it) }
        val isRelCalm = RELATIVE_CALM.any { low.contains(it) }
        val isRelSimilar = RELATIVE_SIMILAR.any { low.contains(it) }
        if ((isRelUpbeat || isRelCalm || isRelSimilar) && !nowTitle.isNullOrBlank()) {
            val seedArtist = nowArtist.orEmpty().trim()
            val opQ = if (seedArtist.isNotBlank()) {
                listOf("artist:\"$seedArtist\"")
            } else {
                listOf(nowTitle)
            }
            val broadQ = buildList {
                if (isRelUpbeat) {
                    add("$seedArtist energetic upbeat hits".trim())
                    add("$nowTitle upbeat remix party".trim())
                } else if (isRelCalm) {
                    add("$seedArtist unplugged acoustic calm".trim())
                    add("$nowTitle soothing soft reprise".trim())
                } else {
                    add("$seedArtist $nowTitle".trim())
                    add("$seedArtist best hits".trim())
                }
            }.distinct()
            val badge = when {
                isRelUpbeat -> "DJ · More Upbeat"
                isRelCalm -> "DJ · Slower & Softer"
                else -> "DJ · Like ${nowTitle.take(16)}"
            }
            return DjSearchBlueprint(
                rawQuery = trimmed,
                cleanQuery = cleanQ,
                intent = "RELATIVE_TO_NOW",
                spotifyOperatorQueries = opQ,
                spotifyBroadQueries = broadQ,
                ytMusicQuery = broadQ.firstOrNull() ?: "$nowTitle $seedArtist".trim(),
                allowRemixesMashups = isRelUpbeat && "remix" !in extractedExcludes,
                excludeTerms = extractedExcludes.toList() + if (isRelCalm) listOf("dj", "remix", "bass boosted", "club") else emptyList(),
                minEnergy = if (isRelUpbeat) 0.65f else null,
                maxEnergy = if (isRelCalm) 0.55f else null,
                targetEnergy = when {
                    isRelUpbeat -> 0.84f
                    isRelCalm -> 0.34f
                    else -> null
                },
                targetBpm = when {
                    isRelUpbeat -> 126f
                    isRelCalm -> 82f
                    else -> null
                },
                arcMode = if (isRelCalm) DjArcMode.WIND_DOWN else DjArcMode.BUILD_PEAK,
                wallpaperMood = when {
                    isRelUpbeat -> MoodPreset.ENERGETIC
                    isRelCalm -> MoodPreset.SOOTHING
                    else -> null
                },
                djBadge = badge,
                needsGroqPass2 = true,
                sourceTier = "Local",
                seedFromNowPlaying = true
            )
        }

        // 3. Detect Era / Year range
        var yearRange: String? = null
        for ((rx, rng) in ERA_RANGES) {
            if (rx.containsMatchIn(low)) {
                yearRange = rng
                break
            }
        }
        if (yearRange == null) {
            val singleYr = Regex("""\b(19[5-9]\d|20[0-2]\d)\b""").find(low)?.groupValues?.get(1)
            if (singleYr != null) yearRange = singleYr
        }

        // 4. Detect 2-act DJ set ("... then ...")
        val isTwoAct = Regex("""\b(then|followed by|fade to|fade into)\b""", RegexOption.IGNORE_CASE).containsMatchIn(low)

        // 5. Leverage existing MoodDialMatrix rule skeleton for core tokens & sacred/regional classification
        val basePlan = MoodDialMatrix.buildCustomSearchPlan(cleanQ)
        val hasMashup = tokens.any { it in setOf("mashup", "mashups", "megamix", "nonstop") }
        val hasRemixDj = tokens.any { it in setOf("dj", "remix", "remixes", "edm", "bass", "club", "trance", "dhol", "roadshow") }
        val hasEnergetic = tokens.any { it in setOf("energetic", "energy", "power", "powerful", "fast", "rock", "tandav", "gym", "workout", "mass", "hype", "high", "intense", "party", "dance") }
        val hasCalm = tokens.any { it in setOf("calm", "peaceful", "soothing", "soft", "slow", "relax", "sleep", "meditation", "lofi", "ambient", "quiet", "gentle", "tired", "exhausted", "duty", "shift", "study", "focus") }
        val hasAlbumWord = modeFilter == SearchModeFilter.ALBUM || tokens.any { it in setOf("album", "ost", "soundtrack", "jukebox") }
        val hasPlaylistWord = modeFilter == SearchModeFilter.PLAYLIST || tokens.any { it in setOf("playlist", "mix", "mixtape", "radio") }
        val hasArtistWord = modeFilter == SearchModeFilter.ARTIST || low.startsWith("by ") || low.contains(" songs by ")

        val blockRemixesExplicit = "remix" in extractedExcludes || "remixes" in extractedExcludes || "dj" in extractedExcludes
        val allowRemixes = !blockRemixesExplicit && (hasMashup || hasRemixDj || basePlan.allowRemixes)

        // Smart default exclusions so energetic/DJ queries don't get polluted by sleepy chants, and calm queries don't get DJ bass
        if (hasEnergetic || hasRemixDj) {
            extractedExcludes.addAll(listOf("sleep", "lullaby", "meditation", "108 times"))
            if (basePlan.isSacredSearch) extractedExcludes.add("slow aarti")
        } else if (hasCalm) {
            extractedExcludes.addAll(listOf("dj", "remix", "bass boosted", "club", "hardstyle"))
        }

        // Determine Intent
        val intent = when {
            isTwoAct -> "TWO_ACT_SET"
            modeFilter == SearchModeFilter.SONG -> "EXACT_SONG"
            hasAlbumWord -> "ALBUM"
            hasPlaylistWord -> "PLAYLIST"
            hasArtistWord -> "ARTIST_FOCUS"
            hasMashup -> "MASHUP"
            hasRemixDj -> "REMIX_DJ"
            tokens.size <= 3 && !hasEnergetic && !hasCalm && !basePlan.isSacredSearch && yearRange == null -> "EXACT_SONG"
            else -> "CONTEXT_MOOD"
        }

        // Build Spotify operator queries (strictly using valid /v1/search field filters)
        val notClause = extractedExcludes
            .filter { !it.contains(" ") && it.length in 3..14 }
            .take(2)
            .joinToString(" ") { "NOT $it" }

        val subjectClean = cleanQ
            .replace(Regex("""\b(album|ost|soundtrack|playlist|songs?|tracks?|music|by)\b""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .ifBlank { cleanQ }

        val operatorQueries = ArrayList<String>(2)
        when (intent) {
            "ALBUM" -> {
                operatorQueries.add("album:\"$subjectClean\"")
                if (yearRange != null) operatorQueries.add("$subjectClean year:$yearRange")
            }
            "ARTIST_FOCUS" -> {
                val yr = if (yearRange != null) " year:$yearRange" else ""
                operatorQueries.add("artist:\"$subjectClean\"$yr".trim())
            }
            "EXACT_SONG" -> {
                val yr = if (yearRange != null) " year:$yearRange" else ""
                operatorQueries.add("track:\"$subjectClean\"$yr".trim())
            }
            else -> {
                if (yearRange != null) {
                    operatorQueries.add("$subjectClean year:$yearRange $notClause".trim())
                } else if (notClause.isNotBlank()) {
                    operatorQueries.add("$cleanQ $notClause".trim())
                }
            }
        }

        val broadQueries = LinkedHashSet<String>()
        broadQueries.addAll(basePlan.trackQueries.take(3))
        if (hasMashup && !broadQueries.any { it.contains("mashup", ignoreCase = true) }) {
            broadQueries.add("$subjectClean mashup DJ Chetas")
            broadQueries.add("$subjectClean non stop megamix")
        }
        if (hasRemixDj && basePlan.isSacredSearch) {
            broadQueries.add("$subjectClean DJ dhol remix")
            broadQueries.add("$subjectClean bass boosted trance")
        }
        if (broadQueries.isEmpty()) broadQueries.add(cleanQ)

        // Infer wallpaper mood
        val wallpaperMood = when {
            hasMashup -> MoodPreset.MASHUPS
            hasRemixDj -> MoodPreset.DJ_EDM
            hasCalm -> MoodPreset.SOOTHING
            basePlan.inferredPreset != null -> basePlan.inferredPreset
            hasEnergetic -> MoodPreset.ENERGETIC
            low.contains("drive") || low.contains("highway") || low.contains("rain") -> MoodPreset.MONSOON_DRIVE
            else -> null
        }

        val arcMode = when {
            isTwoAct -> DjArcMode.TWO_ACT
            hasCalm -> DjArcMode.WIND_DOWN
            hasEnergetic || hasRemixDj || hasMashup -> DjArcMode.BUILD_PEAK
            else -> DjArcMode.CRUISE
        }

        val targetEnergy = when {
            hasEnergetic || hasRemixDj -> 0.84f
            hasMashup -> 0.78f
            hasCalm -> 0.30f
            else -> null
        }
        val minEnergy = when {
            hasEnergetic || hasRemixDj -> 0.60f
            else -> null
        }
        val maxEnergy = when {
            hasCalm -> 0.52f
            else -> null
        }
        val targetBpm = when {
            hasRemixDj || hasMashup -> 126f
            hasEnergetic -> 120f
            hasCalm -> 78f
            else -> null
        }

        val fastPathSimple = (intent == "EXACT_SONG" || intent == "ALBUM") &&
            tokens.size <= 3 &&
            extractedExcludes.isEmpty() &&
            !hasEnergetic && !hasCalm && !hasRemixDj && !hasMashup

        val badgeShort = cleanQ.take(22).trimEnd()
        val djBadge = when (intent) {
            "ALBUM" -> "Album · $badgeShort"
            "ARTIST_FOCUS" -> "Artist · $badgeShort"
            "MASHUP" -> "DJ Mashup · $badgeShort"
            "REMIX_DJ" -> "DJ Remix · $badgeShort"
            "TWO_ACT_SET" -> "DJ Arc · $badgeShort"
            else -> "DJ · $badgeShort"
        }

        return DjSearchBlueprint(
            rawQuery = trimmed,
            cleanQuery = cleanQ,
            intent = intent,
            spotifyOperatorQueries = operatorQueries.distinct().take(2),
            spotifyBroadQueries = broadQueries.toList().take(3),
            ytMusicQuery = basePlan.ytMusicQuery,
            allowRemixesMashups = allowRemixes,
            excludeTerms = extractedExcludes.toList(),
            minEnergy = minEnergy,
            maxEnergy = maxEnergy,
            targetEnergy = targetEnergy,
            targetBpm = targetBpm,
            arcMode = arcMode,
            wallpaperMood = wallpaperMood,
            djBadge = djBadge,
            needsGroqPass2 = !fastPathSimple,
            sourceTier = "Local",
            seedFromNowPlaying = false
        )
    }

    /**
     * Tier 1 On-Device Personal Taste & Vault Matcher (< 2 ms):
     * Scans BeatWall's locally cached mood queues for tracks matching the user's search
     * (excluding any negative-constraint terms) so proven local favorites are surfaced instantly.
     */
    fun findLocalVaultMatches(context: Context, blueprint: DjSearchBlueprint, maxHits: Int = 5): List<SpotifyTrackCandidate> {
        val tokens = blueprint.cleanQuery.lowercase(Locale.US)
            .split(Regex("""[^a-z0-9]+"""))
            .filter { it.length >= 3 && it !in setOf("songs", "song", "music", "tracks", "play", "with", "from", "the", "and") }
        if (tokens.isEmpty()) return emptyList()

        val excludes = blueprint.excludeTerms.map { it.lowercase(Locale.US) }
        val results = ArrayList<SpotifyTrackCandidate>(maxHits)
        val seenIds = HashSet<String>()

        val presetsToScan = buildList {
            blueprint.wallpaperMood?.let { add(it) }
            addAll(MoodPreset.values())
        }.distinct()

        for (preset in presetsToScan) {
            if (results.size >= maxHits) break
            val cached = SpotifyPrefsStore.getCachedMoodQueue(context, preset.id)
            for ((uri, title, artist) in cached) {
                if (results.size >= maxHits) break
                val id = uri.substringAfterLast(":").trim()
                if (id.isBlank() || id in seenIds) continue
                val hay = "$title $artist".lowercase(Locale.US)
                if (excludes.any { ex -> ex.isNotBlank() && hay.contains(ex) }) continue
                val hitCount = tokens.count { hay.contains(it) }
                if (hitCount >= 1 && (tokens.size == 1 || hitCount >= 2 || SpotifyPrefsStore.isTrackLoved(context, title, artist))) {
                    seenIds.add(id)
                    results.add(
                        SpotifyTrackCandidate(
                            id = id,
                            uri = uri,
                            name = title,
                            albumName = "",
                            primaryArtistId = "",
                            primaryArtistName = artist,
                            popularity = 65,
                            durationMs = 210_000L
                        )
                    )
                }
            }
        }
        return results
    }
}
