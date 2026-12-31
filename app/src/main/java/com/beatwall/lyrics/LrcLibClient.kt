package com.beatwall.lyrics

import android.content.Context
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class LrcLibClient(context: Context) {
    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.cacheDir, "lrc_cache").apply { mkdirs() }
    private val maxCacheFiles = 500
    private val memCache = LruCache<String, List<LyricLine>>(40)
    private val anyParensRegex = Regex("""\s*[\(\[\{].*?[\)\]\}]""")
    private val nonWordRegex = Regex("""[^\p{L}\p{N}\s]+""")
    private val multiSpaceRegex = Regex("""\s+""")

    /** BeatWall v28.7 — Predictive Queue Pre-Fetch: silently warms upcoming tracks so lyrics appear at 0ms on beat 1. */
    suspend fun prefetchTrack(rawTitle: String, rawArtist: String, durationMs: Long, rawAlbum: String = "") {
        if (rawTitle.isBlank()) return
        withTimeoutOrNull(4500L) {
            fetchSyncedLyrics(rawTitle, rawArtist, durationMs, rawAlbum)
        }
    }

    fun clearCache() {
        memCache.evictAll()
        try {
            cacheDir.listFiles()?.forEach { it.delete() }
        } catch (_: Throwable) {}
    }

    suspend fun fetchSyncedLyrics(
        rawTitle: String,
        rawArtist: String,
        durationMs: Long,
        rawAlbum: String = ""
    ): List<LyricLine> = withContext(Dispatchers.IO) {
        val clean = TitleSanitizer.clean(rawTitle, rawArtist)
        if (clean.title.isBlank()) return@withContext emptyList()

        val movieAlbum = TitleSanitizer.extractMovieFromTitle(rawTitle)
        val cleanAlbum = TitleSanitizer.cleanAlbum(rawAlbum).ifBlank { movieAlbum }
        val userScriptPref = GalleryPreferences.getLyricScriptPref(appContext)
        val scriptPref = resolveSmartScriptPref(userScriptPref, clean, rawTitle, rawArtist, cleanAlbum)
        val durationSec = if (durationMs > 0L) (durationMs / 1000L).toInt() else 0
        val durBucket = if (durationSec > 0) (durationSec / 4) else 0
        // v7 cache key auto-upgrades cached songs with Smart Script Priority (Devanagari for Sanskrit/Sacred, Odia native, Hinglish/user pref for Bollywood)
        val cacheKey = sha256("v10|${clean.artist.lowercase(Locale.US)}|${clean.title.lowercase(Locale.US)}|${clean.versionTag}|$durBucket|s${scriptPref.id}")
        val memKey = "$cacheKey|$durationSec"
        memCache.get(memKey)?.let {
            com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(appContext, "LRC_CACHE", "hit=mem title='${clean.title.take(32)}' lines=${it.size}", channel = com.beatwall.lyrics.spotify.DiagChannel.LYRICS)
            return@withContext it
        }
        if (isLikelyInstrumentalClassical(clean.title, clean.artist, durationSec)) {
            memCache.put(memKey, emptyList())
            com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(appContext, "LRC_SKIP", "title='${clean.title.take(32)}' reason=instrumental_classical dur=${durationSec}s", channel = com.beatwall.lyrics.spotify.DiagChannel.LYRICS)
            return@withContext emptyList()
        }
        val cooldownUntil = timeoutCooldownMap[memKey]
        if (cooldownUntil != null && System.currentTimeMillis() < cooldownUntil) {
            com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(appContext, "LRC_CACHE", "hit=timeout_cooldown title='${clean.title.take(32)}'", channel = com.beatwall.lyrics.spotify.DiagChannel.LYRICS)
            return@withContext emptyList()
        }

        val cachedFile = File(cacheDir, "$cacheKey.lrc")
        if (cachedFile.exists()) {
            val raw = try { cachedFile.readText() } catch (_: Throwable) { "" }
            if (raw == NO_LYRICS_MARKER || raw == TIMEOUT_NO_LYRICS_MARKER) {
                val ttl = if (raw == TIMEOUT_NO_LYRICS_MARKER) TIMEOUT_DISK_TTL_MS else NO_LYRICS_TTL_MS
                val ageMs = System.currentTimeMillis() - cachedFile.lastModified()
                if (ageMs < ttl) {
                    memCache.put(memKey, emptyList())
                    val tag = if (raw == TIMEOUT_NO_LYRICS_MARKER) "neg_timeout" else "neg_cache"
                    com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(appContext, "LRC_CACHE", "hit=$tag title='${clean.title.take(32)}'", channel = com.beatwall.lyrics.spotify.DiagChannel.LYRICS)
                    return@withContext emptyList()
                }
            } else if (raw.isNotBlank()) {
                cachedFile.setLastModified(System.currentTimeMillis())
                val parsed = LrcParser.parse(raw, durationMs, scriptPref)
                if (isSanityValid(parsed, durationMs)) {
                    memCache.put(memKey, parsed)
                    com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(appContext, "LRC_CACHE", "hit=disk title='${clean.title.take(32)}' lines=${parsed.size}", channel = com.beatwall.lyrics.spotify.DiagChannel.LYRICS)
                    return@withContext parsed
                }
            }
        }

        val strippedTitle = clean.title.replace(anyParensRegex, "").trim()
        val searchTitle = strippedTitle.ifEmpty { clean.title }
        // Preserve remix/acoustic/live tags when querying word-sync APIs so remixes don't get the shorter original!
        val versionedTitle = if (clean.versionTag.isNotEmpty()) clean.title else searchTitle
        val primaryArtist = clean.allArtists.firstOrNull().orEmpty().ifEmpty { clean.artist }
        val netReachable = AtomicBoolean(false)
        val lrclibTimedOut = AtomicBoolean(false)
        val secondaryArtist = clean.allArtists.getOrNull(1).orEmpty()
        val tertiaryArtist = clean.allArtists.getOrNull(2).orEmpty()

        // BeatWall v31.6.0 — True Fast-Cancel Parallel Racing Engine
        // Returns immediately on the first verified word-synced match and cancels all slower providers!
        var syncedLrc: String? = coroutineScope {
            val ch = Channel<Pair<String, String?>>(capacity = 4)
            val jobs = listOf(
                launch(Dispatchers.IO) {
                    var r: String? = null
                    try {
                        r = withTimeoutOrNull(3600L) {
                            var res = queryLyricsPlusApi(versionedTitle, primaryArtist, cleanAlbum, durationSec, scriptPref, netReachable)
                            if (res.isNullOrBlank() && secondaryArtist.isNotBlank()) {
                                res = queryLyricsPlusApi(searchTitle, secondaryArtist, cleanAlbum, durationSec, scriptPref, netReachable)
                            }
                            if (res.isNullOrBlank() && tertiaryArtist.isNotBlank()) {
                                res = queryLyricsPlusApi(searchTitle, tertiaryArtist, cleanAlbum, durationSec, scriptPref, netReachable)
                            }
                            res
                        }
                    } finally {
                        ch.trySend("lp" to r)
                    }
                },
                launch(Dispatchers.IO) {
                    var r: String? = null
                    try {
                        r = withTimeoutOrNull(3000L) {
                            var res = queryUnisonWordSync(versionedTitle, primaryArtist, cleanAlbum, durationSec, netReachable)
                            if (res.isNullOrBlank() && secondaryArtist.isNotBlank()) {
                                res = queryUnisonWordSync(searchTitle, secondaryArtist, cleanAlbum, durationSec, netReachable)
                            }
                            res
                        }
                    } finally {
                        ch.trySend("uni" to r)
                    }
                },
                launch(Dispatchers.IO) {
                    var r: String? = null
                    try {
                        r = withTimeoutOrNull(3000L) {
                            queryNetEaseApi(versionedTitle, primaryArtist, durationSec, clean, netReachable, wordOnly = true)
                        }
                    } finally {
                        ch.trySend("neyrc" to r)
                    }
                },
                launch(Dispatchers.IO) {
                    var out: String? = null
                    try {
                        out = withTimeoutOrNull(5500L) {
                            queryLrclibAll(clean, searchTitle, strippedTitle, primaryArtist, cleanAlbum, durationSec, scriptPref, netReachable)
                        }
                        if (out == null) lrclibTimedOut.set(true)
                    } finally {
                        ch.trySend("lrc" to out)
                    }
                }
            )

            var bestLp: String? = null
            var bestUni: String? = null
            var bestLrc: String? = null
            var wordWinner: String? = null

            for (i in jobs.indices) {
                val (tag, res) = ch.receive()
                val valid = isValidCandidate(res, durationMs, scriptPref)
                if (!valid || res.isNullOrBlank()) continue
                when (tag) {
                    "lp" -> {
                        if (WordSyncConverter.hasWordTimestamps(res)) {
                            wordWinner = res
                            break
                        }
                        bestLp = res
                    }
                    "uni" -> {
                        if (WordSyncConverter.hasWordTimestamps(res)) {
                            wordWinner = res
                            break
                        }
                        bestUni = res
                    }
                    "neyrc" -> {
                        if (WordSyncConverter.hasWordTimestamps(res)) {
                            wordWinner = res
                            break
                        }
                    }
                    "lrc" -> bestLrc = res
                }
            }

            if (wordWinner != null) {
                jobs.forEach { it.cancel() }
                wordWinner
            } else {
                // Priority 2: Verified Line-Synced winners (LRCLIB preferred for strict metadata/duration scoring)
                bestLrc ?: bestLp ?: bestUni
            }
        }

        // BeatWall v31.6.0 — Fast-Cancel Fallback Racing (SimpMusic + NetEase Line-LRC)
        if (syncedLrc.isNullOrBlank()) {
            syncedLrc = coroutineScope {
                val ch = Channel<String?>(capacity = 2)
                val jobs = listOf(
                    launch(Dispatchers.IO) {
                        var r: String? = null
                        try {
                            r = withTimeoutOrNull(3500L) {
                                var res = querySimpMusicApi(searchTitle, primaryArtist, durationSec, clean, scriptPref, netReachable)
                                if (res.isNullOrBlank() && secondaryArtist.isNotBlank()) {
                                    res = querySimpMusicApi(searchTitle, secondaryArtist, durationSec, clean, scriptPref, netReachable)
                                }
                                if (res.isNullOrBlank() && tertiaryArtist.isNotBlank()) {
                                    res = querySimpMusicApi(searchTitle, tertiaryArtist, durationSec, clean, scriptPref, netReachable)
                                }
                                res
                            }
                        } finally {
                            ch.trySend(r)
                        }
                    },
                    launch(Dispatchers.IO) {
                        var r: String? = null
                        try {
                            r = withTimeoutOrNull(3500L) {
                                var res = queryNetEaseApi(searchTitle, primaryArtist, durationSec, clean, netReachable, wordOnly = false)
                                if (res.isNullOrBlank() && secondaryArtist.isNotBlank()) {
                                    res = queryNetEaseApi(searchTitle, secondaryArtist, durationSec, clean, netReachable, wordOnly = false)
                                }
                                res
                            }
                        } finally {
                            ch.trySend(r)
                        }
                    }
                )
                var winner: String? = null
                for (i in jobs.indices) {
                    val res = ch.receive()
                    if (isValidCandidate(res, durationMs, scriptPref)) {
                        winner = res
                        break
                    }
                }
                if (winner != null) jobs.forEach { it.cancel() }
                winner
            }
        }

        // Tier 4 fake plain-text timestamp synthesis intentionally REMOVED:
        // Only genuine, verified time-synced LRCs are shown (no more 10-40s out-of-sync guessed words!).
        val parsed = if (!syncedLrc.isNullOrBlank()) LrcParser.parse(syncedLrc, durationMs, scriptPref) else emptyList()
        if (syncedLrc.isNullOrBlank() || !isSanityValid(parsed, durationMs)) {
            val missReason = when {
                !syncedLrc.isNullOrBlank() -> "sanity_reject"
                lrclibTimedOut.get() -> "lrclib_timeout"
                !netReachable.get() -> "net_unreachable"
                else -> "not_found_404"
            }
            com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(
                appContext,
                "LRC_MISS",
                "title='${clean.title.take(32)}' reason=$missReason dur=${durationSec}s",
                channel = com.beatwall.lyrics.spotify.DiagChannel.LYRICS
            )
            // Anti-poisoning guard: NEVER cache NO_LYRICS_MARKER if LRCLIB timed out,
            // but set a short 10-min in-memory cooldown so we don't hammer a slow server on the same track.
            if (lrclibTimedOut.get()) {
                if (timeoutCooldownMap.size >= 64) {
                    val now = System.currentTimeMillis()
                    timeoutCooldownMap.entries.removeAll { it.value <= now }
                    if (timeoutCooldownMap.size >= 64) timeoutCooldownMap.clear()
                }
                timeoutCooldownMap[memKey] = System.currentTimeMillis() + TIMEOUT_COOLDOWN_MS
                // BeatWall v31.9: If other providers were reachable (phone online) and still missed,
                // persist a 7-day disk timeout marker so regional/Vedic tracks don't burn 10s+ on cellular.
                if (netReachable.get() && durationSec > 0) {
                    writeTextAtomic(cachedFile, TIMEOUT_NO_LYRICS_MARKER)
                    trimCacheIfNeeded()
                }
            } else if (netReachable.get() && durationSec > 0) {
                writeTextAtomic(cachedFile, NO_LYRICS_MARKER)
                trimCacheIfNeeded()
                memCache.put(memKey, emptyList())
            }
            emptyList()
        } else {
            if (durationSec > 0) {
                writeTextAtomic(cachedFile, syncedLrc)
                trimCacheIfNeeded()
            }
            memCache.put(memKey, parsed)
            parsed
        }
    }

    private fun isValidCandidate(rawLrc: String?, durationMs: Long, scriptPref: LyricScriptPref): Boolean {
        if (rawLrc.isNullOrBlank()) return false
        return isSanityValid(LrcParser.parse(rawLrc, durationMs, scriptPref), durationMs)
    }

    private suspend fun queryLrclibAll(
        clean: TitleSanitizer.CleanTrack,
        searchTitle: String,
        strippedTitle: String,
        primaryArtist: String,
        cleanAlbum: String,
        durationSec: Int,
        scriptPref: LyricScriptPref,
        netReachable: AtomicBoolean
    ): String? = coroutineScope {
        // Run exact /api/get and fuzzy /api/search in PARALLEL so /api/search is never starved on mobile 4G/5G!
        val exactDeferred = async(Dispatchers.IO) {
            var res: String? = null
            if (cleanAlbum.isNotBlank()) {
                res = queryGetEndpoint(clean.title, clean.artist, cleanAlbum, durationSec, clean, netReachable)
            }
            if (res.isNullOrBlank()) {
                res = queryGetEndpoint(searchTitle, primaryArtist, "", durationSec, clean, netReachable)
            }
            if (res.isNullOrBlank() && clean.allArtists.size >= 2) {
                res = queryGetEndpoint(searchTitle, clean.allArtists[1], "", durationSec, clean, netReachable)
            }
            if (res.isNullOrBlank() && strippedTitle.isNotEmpty() && strippedTitle != searchTitle) {
                res = queryGetEndpoint(strippedTitle, primaryArtist, "", durationSec, clean, netReachable)
            }
            res
        }
        val searchDeferred = async(Dispatchers.IO) {
            var res = querySearchEndpoint(searchTitle, primaryArtist, durationSec, clean, scriptPref, netReachable)
            if (res.isNullOrBlank() && clean.allArtists.size >= 2) {
                res = querySearchEndpoint(searchTitle, clean.allArtists[1], durationSec, clean, scriptPref, netReachable)
            }
            if (res.isNullOrBlank() && clean.allArtists.size >= 3) {
                res = querySearchEndpoint(searchTitle, clean.allArtists[2], durationSec, clean, scriptPref, netReachable)
            }
            if (res.isNullOrBlank()) {
                // BeatWall v28.2 — Regional/Stotram transliteration & subtitle-stripped fallback pass
                for (altTitle in TitleSanitizer.generateAlternateTitles(searchTitle).take(2)) {
                    res = querySearchEndpoint(altTitle, primaryArtist, durationSec, clean, scriptPref, netReachable)
                    if (!res.isNullOrBlank()) break
                    if (primaryArtist.isNotBlank()) {
                        res = querySearchEndpoint(altTitle, "", durationSec, clean, scriptPref, netReachable)
                        if (!res.isNullOrBlank()) break
                    }
                }
            }
            if (res.isNullOrBlank() && primaryArtist.isNotBlank()) {
                // Final title-only search fallback (still strictly scored by artist + duration in scoreCandidate!)
                res = querySearchEndpoint(searchTitle, "", durationSec, clean, scriptPref, netReachable)
            }
            res
        }
        val exactRes = exactDeferred.await()
        if (!exactRes.isNullOrBlank()) exactRes else searchDeferred.await()
    }

    /** Allows ONLY English/Hinglish (Latin), Hindi & Sanskrit (Devanagari), and Odia scripts. Rejects Urdu/Arabic/etc. */
    private fun isAllowedScript(lines: List<LyricLine>): Boolean {
        var allowedLetters = 0
        var disallowedLetters = 0
        for (line in lines) {
            if (line.isInterlude) continue
            for (ch in line.text) {
                if (!ch.isLetter()) continue
                val code = ch.code
                val ok = (ch in 'A'..'Z') || (ch in 'a'..'z') ||
                    (code in 0x00C0..0x024F) || // Latin extended
                    (code in 0x0900..0x097F) || // Devanagari (Hindi & Sanskrit)
                    (code in 0x0B00..0x0B7F)    // Odia
                if (ok) allowedLetters++ else disallowedLetters++
            }
        }
        val total = allowedLetters + disallowedLetters
        if (total == 0) return false
        return disallowedLetters == 0
    }

    private fun isSanityValid(parsed: List<LyricLine>, durationMs: Long): Boolean {
        val realLines = parsed.filter { !it.isInterlude }
        if (realLines.size < 3) return false
        if (!isAllowedScript(realLines)) return false
        if (durationMs > 15_000L && realLines.last().timeMs > durationMs + 18_000L) return false
        // Reject original 2:30 lyrics accidentally matched to a 5:18 remix/extended cut
        if (durationMs >= 120_000L && realLines.last().timeMs < (durationMs * 45L) / 100L) return false
        return true
    }

    private fun normalize(s: String): String {
        val stripped = Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("""\p{InCombiningDiacriticalMarks}+"""), "")
            .replace(anyParensRegex, " ")
            .lowercase(Locale.US)
            .replace(nonWordRegex, " ")
            .replace(Regex("""\bshiva\b"""), "shiv")
            .replace(Regex("""\bganesha\b"""), "ganesh")
            .replace(Regex("""\btandava\b"""), "tandav")
            .replace(Regex("""\bstotram\b"""), "stotra")
            .replace(Regex("""\brudrashtaka\b"""), "rudrashtakam")
            .replace(Regex("""\b(shree|sri)\b"""), "shri")
            .replace(Regex("""\baarti\b"""), "arti")
            .replace(multiSpaceRegex, " ")
            .trim()
        return stripped
    }

    private fun tokenOverlap(expected: String, candidate: String): Float {
        val eNorm = normalize(expected)
        val cNorm = normalize(candidate)
        if (eNorm.isEmpty() || cNorm.isEmpty()) return 0f
        if (eNorm == cNorm) return 1.0f
        if (eNorm.length >= 4 && (cNorm.contains(eNorm) || eNorm.contains(cNorm))) return 0.90f

        val eTokens = eNorm.split(" ").filter { it.length >= 2 }.toSet()
        val cTokens = cNorm.split(" ").filter { it.length >= 2 }.toSet()
        if (eTokens.isEmpty() || cTokens.isEmpty()) {
            return if (eNorm == cNorm) 1.0f else 0f
        }
        val common = eTokens.intersect(cTokens).size
        if (common == 0) return 0f
        val recall = common.toFloat() / eTokens.size.toFloat()
        val precision = common.toFloat() / cTokens.size.toFloat()
        return (2f * recall * precision) / (recall + precision)
    }

    /**
     * Strict candidate scorer: returns -1f if candidate should be REJECTED,
     * otherwise returns a positive quality score (higher is better).
     */
    private fun scoreCandidate(
        candTitle: String,
        candArtist: String,
        candDurSec: Int,
        targetDurSec: Int,
        clean: TitleSanitizer.CleanTrack
    ): Float {
        val tScore = maxOf(
            tokenOverlap(clean.title, candTitle),
            tokenOverlap(clean.title.replace(anyParensRegex, "").trim(), candTitle)
        )
        // Strict title gate: reject unrelated songs immediately
        if (tScore < 0.55f) return -1f

        val artistTargets = if (clean.allArtists.isNotEmpty()) clean.allArtists else listOf(clean.artist)
        var aScore = tokenOverlap(clean.artist, candArtist)
        for (a in artistTargets) {
            if (a.isNotBlank()) {
                aScore = maxOf(aScore, tokenOverlap(a, candArtist))
            }
        }

        // Smart duration gate: 6s default; stretches to 10s ONLY when title + artist overlap >= 90% (fixes Spotify remaster/fade deltas)
        val durDiff = if (targetDurSec > 0 && candDurSec > 0) abs(candDurSec - targetDurSec) else -1
        val maxAllowedDurDiff = if (tScore >= 0.88f && aScore >= 0.50f) 10 else MAX_DURATION_DIFF_SEC
        if (durDiff > maxAllowedDurDiff) return -1f

        // Strict artist gate: if we know the artist, require artist overlap unless title+duration are near-exact
        if (clean.artist.isNotBlank() && aScore < 0.30f) {
            val nearExactTitleAndDur = tScore >= 0.90f && durDiff in 0..2
            if (!nearExactTitleAndDur) return -1f
        }

        // Version modifier check (Live / Unplugged / Reprise / Slowed / Remix / Lofi)
        val candVersion = TitleSanitizer.extractVersionTag(candTitle)
        var versionBonus = 0f
        if (clean.versionTag.isNotEmpty()) {
            if (candVersion == clean.versionTag) {
                versionBonus = 25f
            } else if (durDiff < 0 || durDiff > 3) {
                // Playing an Unplugged/Live/Reprise/Slowed track, candidate doesn't match version or exact length -> reject
                return -1f
            } else {
                versionBonus = -15f
            }
        } else if (candVersion.isNotEmpty()) {
            // Playing normal studio track, but candidate is live/remix/slowed/karaoke -> reject unless exact length
            if (durDiff < 0 || durDiff > 2) return -1f
            versionBonus = -20f
        }

        val durScore = when {
            durDiff < 0 -> 5f
            durDiff <= 1 -> 35f
            durDiff <= 3 -> 25f
            else -> 12f - (durDiff - 3) * 3f
        }
        return (tScore * 50f) + (aScore * 30f) + durScore + versionBonus
    }

    private suspend fun queryLyricsPlusApi(
        title: String,
        artist: String,
        album: String,
        durationSec: Int,
        scriptPref: LyricScriptPref,
        netReachable: AtomicBoolean
    ): String? {
        val tEnc = try { URLEncoder.encode(title.trim(), "UTF-8") } catch (_: Exception) { return null }
        val aEnc = try { URLEncoder.encode(artist.trim(), "UTF-8") } catch (_: Exception) { return null }
        val albPart = if (album.isNotBlank()) "&album=${URLEncoder.encode(album.trim(), "UTF-8")}" else ""
        val durPart = if (durationSec > 0) "&duration=$durationSec" else ""
        val path = "/v2/lyrics/get?title=$tEnc&artist=$aEnc$albPart$durPart&source=apple,lyricsplus,musixmatch-word,musixmatch,spotify"
        val preferRomanized = scriptPref == LyricScriptPref.ROMANIZED

        for (mirror in LYRICSPLUS_MIRRORS) {
            try {
                val (code, body) = httpGetWithCode(URL("$mirror$path"), netReachable, timeoutMs = 2200)
                if (code == 200 && !body.isNullOrBlank()) {
                    val converted = WordSyncConverter.lyricsPlusJsonToEnhancedLrc(body, preferRomanized)
                    if (!converted.isNullOrBlank() && LrcParser.parse(converted).isNotEmpty()) {
                        return converted
                    }
                    // Backend returned 200 but unusable payload; stop trying mirrors
                    return null
                }
                if (code == 404) {
                    // Clean not-found from KPOE; don't waste time polling other mirrors
                    return null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Timeout or network error on this mirror -> fall through to next mirror
            }
        }
        return null
    }

    private suspend fun queryGetEndpoint(
        title: String,
        artist: String,
        album: String,
        durationSec: Int,
        clean: TitleSanitizer.CleanTrack,
        netReachable: AtomicBoolean
    ): String? {
        return try {
            val t = URLEncoder.encode(title, "UTF-8")
            val a = URLEncoder.encode(artist, "UTF-8")
            val albPart = if (album.isNotBlank()) "&album_name=${URLEncoder.encode(album, "UTF-8")}" else ""
            val durPart = if (durationSec > 0) "&duration=$durationSec" else ""
            val url = URL("https://lrclib.net/api/get?track_name=$t&artist_name=$a$albPart$durPart")
            val body = httpGet(url, netReachable) ?: return null
            val json = JSONObject(body)
            val synced = json.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" } ?: return null
            val candDur = json.optInt("duration", 0)
            if (durationSec > 0 && candDur > 0 && abs(candDur - durationSec) > MAX_DURATION_DIFF_SEC) {
                return null
            }
            val candTitle = json.optString("trackName", title)
            val candArtist = json.optString("artistName", artist)
            if (scoreCandidate(candTitle, candArtist, candDur, durationSec, clean) < 0f) return null
            synced
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * BeatWall v23.3 — Smart Script Priority:
     * When set to AUTO, automatically prioritizes Devanagari for Sanskrit/Sacred tracks,
     * native Odia for Odia tracks, and clean Hinglish/Latin tiebreaker for Hindi/Bollywood & English.
     */
    private fun resolveSmartScriptPref(
        userPref: LyricScriptPref,
        clean: TitleSanitizer.CleanTrack,
        rawTitle: String,
        rawArtist: String,
        cleanAlbum: String
    ): LyricScriptPref {
        if (userPref != LyricScriptPref.AUTO) return userPref
        val rawAll = "$rawTitle $rawArtist $cleanAlbum"
        if (rawAll.any { it.code in 0x0900..0x097F || it.code in 0x0B00..0x0B7F }) {
            return LyricScriptPref.NATIVE
        }
        val hay = "${clean.title} ${clean.artist} $cleanAlbum".lowercase(Locale.US)
        if (SANSKRIT_SACRED_HINTS.any { hay.contains(it) } || ODIA_SCRIPT_HINTS.any { hay.contains(it) }) {
            return LyricScriptPref.NATIVE
        }
        return LyricScriptPref.AUTO
    }

    private fun scriptBonus(syncedLrc: String, pref: LyricScriptPref): Float {
        val sample = syncedLrc.take(600)
        val isLatin = LrcParser.isMostlyLatin(sample)
        val hasNative = LrcParser.hasNonLatinLetters(sample)
        return when (pref) {
            LyricScriptPref.ROMANIZED -> if (isLatin) 16f else -6f
            LyricScriptPref.NATIVE -> if (hasNative) 18f else -6f
            LyricScriptPref.AUTO -> if (isLatin) 4f else 0f
        }
    }

    private suspend fun querySearchEndpoint(
        title: String,
        artist: String,
        durationSec: Int,
        clean: TitleSanitizer.CleanTrack,
        scriptPref: LyricScriptPref,
        netReachable: AtomicBoolean
    ): String? {
        return try {
            val q = URLEncoder.encode("$artist $title".trim(), "UTF-8")
            val url = URL("https://lrclib.net/api/search?q=$q")
            val body = httpGet(url, netReachable) ?: return null
            val arr = JSONArray(body)
            var bestSynced: String? = null
            var bestScore = -1f
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val synced = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" } ?: continue
                val candTitle = obj.optString("trackName", obj.optString("name", ""))
                val candArtist = obj.optString("artistName", "")
                val candDur = obj.optInt("duration", 0)
                val baseSc = scoreCandidate(candTitle, candArtist, candDur, durationSec, clean)
                if (baseSc < 0f) continue
                val sc = baseSc + scriptBonus(synced, scriptPref)
                if (sc > bestScore) {
                    bestScore = sc
                    bestSynced = synced
                }
            }
            bestSynced
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun querySimpMusicApi(
        title: String,
        artist: String,
        durationSec: Int,
        clean: TitleSanitizer.CleanTrack,
        scriptPref: LyricScriptPref,
        netReachable: AtomicBoolean
    ): String? {
        return try {
            val q = URLEncoder.encode("$title $artist".trim(), "UTF-8")
            val url = URL("https://api-lyrics.simpmusic.org/v1/search?q=$q")
            val body = httpGet(url, netReachable) ?: return null
            val root = JSONObject(body)
            val data = root.optJSONArray("data") ?: return null
            var bestSynced: String? = null
            var bestScore = -1f
            for (i in 0 until data.length()) {
                val obj = data.getJSONObject(i)
                val synced = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
                    ?: obj.optString("lrc").takeIf { it.isNotBlank() && it != "null" }
                    ?: continue
                val candTitle = obj.optString("title", obj.optString("trackName", obj.optString("songTitle", "")))
                val candArtist = obj.optString("artist", obj.optString("artistName", ""))
                val candDur = obj.optInt("duration", 0)
                val baseSc = scoreCandidate(candTitle, candArtist, candDur, durationSec, clean)
                if (baseSc < 0f) continue
                val sc = baseSc + scriptBonus(synced, scriptPref)
                if (sc > bestScore) {
                    bestScore = sc
                    bestSynced = synced
                }
            }
            bestSynced
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun queryUnisonWordSync(
        title: String,
        artist: String,
        album: String,
        durationSec: Int,
        netReachable: AtomicBoolean
    ): String? {
        return try {
            val sEnc = URLEncoder.encode(title.trim(), "UTF-8")
            val aEnc = URLEncoder.encode(artist.trim(), "UTF-8")
            val albPart = if (album.isNotBlank()) "&album=${URLEncoder.encode(album.trim(), "UTF-8")}" else ""
            val durPart = if (durationSec > 0) "&duration=$durationSec" else ""
            val url = URL("https://unison.betterlyrics.org/lyrics?song=$sEnc&artist=$aEnc$albPart$durPart")
            val body = httpGet(url, netReachable, timeoutMs = 2200) ?: return null
            val trimmed = body.trim()
            if (trimmed.isEmpty()) return null

            val rawPayload = if (trimmed.startsWith("{")) {
                val obj = JSONObject(trimmed)
                obj.optString("ttml", "").takeIf { it.isNotBlank() && it != "null" }
                    ?: obj.optString("lyrics", "").takeIf { it.isNotBlank() && it != "null" }
                    ?: obj.optString("lrc", "").takeIf { it.isNotBlank() && it != "null" }
                    ?: return null
            } else {
                trimmed
            }

            val converted = if (rawPayload.contains("<p", ignoreCase = true) || rawPayload.contains("<tt", ignoreCase = true)) {
                WordSyncConverter.ttmlToEnhancedLrc(rawPayload)
            } else {
                rawPayload
            }
            if (!converted.isNullOrBlank() && LrcParser.parse(converted).isNotEmpty()) converted else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun queryNetEaseApi(
        title: String,
        artist: String,
        durationSec: Int,
        clean: TitleSanitizer.CleanTrack,
        netReachable: AtomicBoolean,
        wordOnly: Boolean = false
    ): String? {
        return try {
            val q = URLEncoder.encode("$title $artist".trim(), "UTF-8")
            val searchUrl = URL("https://music.163.com/api/search/get/web?s=$q&type=1&limit=5")
            val searchBody = httpGet(searchUrl, netReachable, timeoutMs = if (wordOnly) 2200 else 3500) ?: return null
            val songs = JSONObject(searchBody)
                .optJSONObject("result")
                ?.optJSONArray("songs") ?: return null

            var bestSongId = -1L
            var bestScore = -1f
            for (i in 0 until songs.length()) {
                val s = songs.getJSONObject(i)
                val id = s.optLong("id", -1L)
                if (id <= 0L) continue
                val candTitle = s.optString("name", "")
                val artistsArr = s.optJSONArray("artists")
                val candArtists = StringBuilder()
                if (artistsArr != null) {
                    for (aIdx in 0 until artistsArr.length()) {
                        val aName = artistsArr.optJSONObject(aIdx)?.optString("name", "").orEmpty()
                        if (aName.isNotBlank()) {
                            if (candArtists.isNotEmpty()) candArtists.append(", ")
                            candArtists.append(aName)
                        }
                    }
                }
                val candDurSec = (s.optLong("duration", 0L) / 1000L).toInt()
                val sc = scoreCandidate(candTitle, candArtists.toString(), candDurSec, durationSec, clean)
                if (sc > bestScore) {
                    bestScore = sc
                    bestSongId = id
                }
            }
            if (bestSongId <= 0L) return null

            // Request both native word-by-word YRC (yv=-1) and line-level LRC (lv=1)
            val lyricUrl = URL("https://music.163.com/api/song/lyric?id=$bestSongId&lv=1&yv=-1")
            val lyricBody = httpGet(lyricUrl, netReachable, timeoutMs = if (wordOnly) 2200 else 3500) ?: return null
            val rootObj = JSONObject(lyricBody)
            val rawYrc = rootObj.optJSONObject("yrc")
                ?.optString("lyric")
                ?.takeIf { it.isNotBlank() && it != "null" }
            if (rawYrc != null) {
                val converted = WordSyncConverter.yrcToEnhancedLrc(rawYrc)
                if (!converted.isNullOrBlank() && LrcParser.parse(converted).isNotEmpty()) {
                    return converted
                }
            }
            if (wordOnly) return null

            val lrc = rootObj
                .optJSONObject("lrc")
                ?.optString("lyric")
                ?.takeIf { it.isNotBlank() && it != "null" }
            if (lrc != null && LrcParser.parse(lrc).isNotEmpty()) lrc else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun httpGet(url: URL, netReachable: AtomicBoolean? = null, timeoutMs: Int = 1800): String? {
        val (code, body) = httpGetWithCode(url, netReachable, timeoutMs)
        return if (code == 200) body else null
    }

    private suspend fun httpGetWithCode(url: URL, netReachable: AtomicBoolean? = null, timeoutMs: Int = 1800): Pair<Int, String?> {
        var lastEx: Exception? = null
        for (attempt in 0..1) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "BeatWall/31.6.0 (https://github.com/beatwall)")
            }
            try {
                val code = conn.responseCode
                if (code in 200..499) netReachable?.set(true)
                if (code in 500..599 && attempt == 0) {
                    delay(250L)
                    continue
                }
                val body = if (code == 200) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    null
                }
                return Pair(code, body)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastEx = e
                if (e is java.net.SocketTimeoutException) break
                if (attempt == 0) {
                    delay(250L)
                }
            } finally {
                conn.disconnect()
            }
        }
        throw lastEx ?: java.io.IOException("HTTP request failed")
    }

    private fun writeTextAtomic(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(content)
            if (!tmp.renameTo(target)) {
                target.writeText(content)
                tmp.delete()
            }
        } catch (_: Throwable) {
            try { tmp.delete() } catch (_: Throwable) {}
        }
    }

    private fun trimCacheIfNeeded() {
        val files = cacheDir.listFiles() ?: return
        if (files.size <= maxCacheFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxCacheFiles)
            .forEach { it.delete() }
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }


    private fun isLikelyInstrumentalClassical(title: String, artist: String, durationSec: Int): Boolean {
        val hay = "$title $artist".lowercase(Locale.US)
        if (durationSec >= 540 && INSTRUMENTAL_CLASSICAL_REGEX.containsMatchIn(hay)) return true
        if (INSTRUMENTAL_MAESTRO_REGEX.containsMatchIn(artist.lowercase(Locale.US)) &&
            (durationSec >= 360 || INSTRUMENTAL_CLASSICAL_REGEX.containsMatchIn(title.lowercase(Locale.US)))
        ) {
            return true
        }
        return false
    }

    companion object {
        private const val TIMEOUT_COOLDOWN_MS = 10L * 60L * 1000L
        private val timeoutCooldownMap = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private val INSTRUMENTAL_CLASSICAL_REGEX = Regex("\\b(raga|raag|rag|alap|gat in|teentaal|jhaptal|ektaal|sitar|sarod|bansuri|santoor|shehnai|tabla solo|sarangi|veena|instrumental)\\b")
        private val INSTRUMENTAL_MAESTRO_REGEX = Regex("\\b(ravi shankar|hariprasad chaurasia|zakir hussain|shivkumar sharma|amjad ali khan|nikhil banerjee|vilayat khan|bismillah khan|rishab rikhiram)\\b")
        private const val NO_LYRICS_MARKER = "__NO_SYNCED_LYRICS__"
        private const val NO_LYRICS_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        private const val TIMEOUT_DISK_TTL_MS = 7L * 24L * 60L * 60L * 1000L
        private const val TIMEOUT_NO_LYRICS_MARKER = "__BEATWALL_LRC_TIMEOUT__"
        private const val MAX_DURATION_DIFF_SEC = 6
        private val LYRICSPLUS_MIRRORS = listOf(
            "https://lyricsplus.binimum.org",
            "https://lyricsplus.atomix.one",
            "https://lyricsplus.prjktla.workers.dev"
        )
        private val SANSKRIT_SACRED_HINTS = listOf(
            "sanskrit", "stotram", "stotra", "ashtakam", "ashtottaram", "ashtothram",
            "mantra", "shloka", "sloka", "chalisa", "aarti", "suprabhatam", "kavacham",
            "sahasranamam", "stuti", "namavali", "vedic", "upanishad", "gayatri",
            "bhajan", "kirtan", "vandana", "rudram", "tandava", "mahishasura",
            "hanuman", "govinda", "narayana", "bhagavad", "shiva", "vishnu"
        )
        private val ODIA_SCRIPT_HINTS = listOf(
            "odia", "oriya", "odissi", "jagannath", "sambalpuri", "kalinga",
            "human sagar", "humane sagar", "aseema panda", "kuldeep pattnaik",
            "diptirekha", "sricharan", "swayam padhi", "ira mohanty", "akshaya mohanty",
            "pranab patnaik", "sikandar alam"
        )
    }
}
