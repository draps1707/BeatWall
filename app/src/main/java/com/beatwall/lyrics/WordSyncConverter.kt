package com.beatwall.lyrics

import org.json.JSONObject
import java.util.Locale

/**
 * BeatWall v21.5 — Zero-Dependency Word-by-Word & Syllable Lyrics Converter
 *
 * Converts native word/syllable-synced formats into Enhanced LRC (`[mm:ss.xx] <mm:ss.xx>word ...`):
 * - LyricsPlus / KPOE JSON (Apple Music, Musixmatch Word-by-Word, LyricsPlus, Spotify)
 * - TTML (Unison / Better Lyrics `<p begin=...><span begin=...>word</span></p>`)
 * - NetEase YRC (`[lineStartMs,lineDurMs](wordStartMs,wordDurMs,0)word...`)
 */
object WordSyncConverter {

    private val P_TAG_REGEX = Regex(
        """<p\b([^>]*)>(.*?)</p>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val SPAN_TAG_REGEX = Regex(
        """<span\b([^>]*)>(.*?)</span>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val BEGIN_ATTR_REGEX = Regex(
        """\bbegin\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val ANY_XML_TAG_REGEX = Regex("""<[^>]+>""")
    private val YRC_LINE_REGEX = Regex("""^\[(\d+),(\d+)\](.*)$""")
    private val YRC_WORD_REGEX = Regex("""\((\d+),(\d+),\d+\)([^(\r\n]*)""")
    private val ENHANCED_TAG_CHECK = Regex("""<\d{1,2}:\d{2}\.\d{2,3}>""")

    fun hasWordTimestamps(lrc: String?): Boolean {
        if (lrc.isNullOrBlank()) return false
        return ENHANCED_TAG_CHECK.containsMatchIn(lrc)
    }

    fun formatLrcTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val mins = safe / 60_000L
        val secs = (safe % 60_000L) / 1000L
        val cs = (safe % 1000L) / 10L
        return String.format(Locale.US, "%02d:%02d.%02d", mins, secs, cs)
    }

    /** Parses TTML time expressions: `hh:mm:ss.xxx`, `mm:ss.xxx`, `ss.xxx`, or `123.45s`. */
    fun parseTtmlTimeMs(raw: String): Long? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (s.endsWith("ms", ignoreCase = true)) {
            return s.dropLast(2).trim().toDoubleOrNull()?.toLong()
        }
        if (s.endsWith("s", ignoreCase = true)) {
            return s.dropLast(1).trim().toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        }
        val parts = s.split(':')
        return try {
            when (parts.size) {
                1 -> (parts[0].toDouble() * 1000.0).toLong()
                2 -> {
                    val m = parts[0].toLong()
                    val sec = parts[1].toDouble()
                    (m * 60_000L + (sec * 1000.0).toLong())
                }
                3 -> {
                    val h = parts[0].toLong()
                    val m = parts[1].toLong()
                    val sec = parts[2].toDouble()
                    (h * 3_600_000L + m * 60_000L + (sec * 1000.0).toLong())
                }
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun unescapeXml(s: String): String {
        if (!s.contains('&')) return s
        return s
            .replace("&amp;", "&")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
    }

    /**
     * Converts LyricsPlus (KPOE v2) JSON response into Enhanced LRC.
     * Supports both `type == "Word"` (with `syllabus[]` millisecond tokens) and `type == "Line"`.
     */
    fun lyricsPlusJsonToEnhancedLrc(jsonBody: String, preferRomanized: Boolean = false): String? {
        if (jsonBody.isBlank()) return null
        return try {
            val root = JSONObject(jsonBody)
            val lyricsArr = root.optJSONArray("lyrics") ?: return null
            if (lyricsArr.length() < 3) return null

            val out = StringBuilder()
            var lineCount = 0

            for (i in 0 until lyricsArr.length()) {
                val item = lyricsArr.optJSONObject(i) ?: continue
                val lineTimeMs = item.optLong("time", -1L)
                if (lineTimeMs < 0L) continue

                val rawLineText = item.optString("text", "")
                    .replace('\n', ' ')
                    .replace('\r', ' ')
                    .trim()
                val translitText = item.optJSONObject("transliteration")
                    ?.optString("text", "")
                    .orEmpty()
                    .replace('\n', ' ')
                    .replace('\r', ' ')
                    .trim()

                val syllabusArr = item.optJSONArray("syllabus")
                val tokens = ArrayList<Pair<Long, String>>()
                if (syllabusArr != null && syllabusArr.length() >= 2) {
                    for (j in 0 until syllabusArr.length()) {
                        val sObj = syllabusArr.optJSONObject(j) ?: continue
                        val wMs = sObj.optLong("time", -1L)
                        val wTxt = sObj.optString("text", "")
                            .replace('\n', ' ')
                            .replace('\r', ' ')
                        if (wMs >= 0L && wTxt.isNotEmpty()) {
                            tokens.add(Pair(wMs, wTxt))
                        }
                    }
                }

                if (tokens.size >= 2) {
                    val lineStart = minOf(lineTimeMs, tokens.first().first)
                    val hasEmbeddedSpaces = tokens.any { it.second.contains(' ') }
                    val needsAutoSpaces = !hasEmbeddedSpaces && rawLineText.contains(' ')

                    out.append('[').append(formatLrcTime(lineStart)).append("] ")
                    for (idx in tokens.indices) {
                        val (wMs, wTxt) = tokens[idx]
                        if (needsAutoSpaces && idx > 0) {
                            val prevTxt = tokens[idx - 1].second
                            val addSpace = !prevTxt.endsWith(' ') && !wTxt.startsWith(' ') &&
                                !wTxt.startsWith(',') && !wTxt.startsWith('.') && !wTxt.startsWith('!') &&
                                !wTxt.startsWith('?') && !wTxt.startsWith('\'') && !wTxt.startsWith('’')
                            if (addSpace) out.append(' ')
                        }
                        out.append('<').append(formatLrcTime(wMs)).append('>').append(wTxt)
                    }
                    out.append('\n')
                    lineCount++
                } else {
                    val chosenLine = if (preferRomanized && translitText.isNotEmpty()) translitText else rawLineText
                    if (chosenLine.isNotEmpty()) {
                        out.append('[').append(formatLrcTime(lineTimeMs)).append("] ").append(chosenLine).append('\n')
                        lineCount++
                    }
                }
            }
            if (lineCount >= 3) out.toString() else null
        } catch (_: Throwable) {
            null
        }
    }

    /** Converts TTML XML (Unison / Better Lyrics) into Enhanced LRC. */
    fun ttmlToEnhancedLrc(ttml: String): String? {
        if (!ttml.contains("<p", ignoreCase = true)) return null
        val out = StringBuilder()
        var lineCount = 0

        for (pMatch in P_TAG_REGEX.findAll(ttml)) {
            val attrs = pMatch.groupValues[1]
            val body = pMatch.groupValues[2]
            val pBeginRaw = BEGIN_ATTR_REGEX.find(attrs)?.groupValues?.get(1) ?: continue
            val pBeginMs = parseTtmlTimeMs(pBeginRaw) ?: continue

            val spanMatches = SPAN_TAG_REGEX.findAll(body).toList()
            val timedSpans = spanMatches.mapNotNull { sm ->
                val sAttrs = sm.groupValues[1]
                // Skip background-vocal / translation role spans if marked x-bg or x-roman
                if (sAttrs.contains("x-roman", ignoreCase = true) ||
                    sAttrs.contains("x-translation", ignoreCase = true)
                ) return@mapNotNull null
                val sBeginRaw = BEGIN_ATTR_REGEX.find(sAttrs)?.groupValues?.get(1) ?: return@mapNotNull null
                val sBeginMs = parseTtmlTimeMs(sBeginRaw) ?: return@mapNotNull null
                val rawText = unescapeXml(ANY_XML_TAG_REGEX.replace(sm.groupValues[2], ""))
                    .replace('\n', ' ')
                    .replace('\r', ' ')
                if (rawText.isEmpty()) return@mapNotNull null
                Pair(sBeginMs, rawText)
            }

            if (timedSpans.size >= 2) {
                val lineStart = minOf(pBeginMs, timedSpans.first().first)
                out.append('[').append(formatLrcTime(lineStart)).append("] ")
                for (idx in timedSpans.indices) {
                    val (wMs, wTxt) = timedSpans[idx]
                    // Preserve exact whitespace between spans (if previous span didn't end with space and next doesn't start with space/punct)
                    if (idx > 0) {
                        val prevTxt = timedSpans[idx - 1].second
                        val needsSpace = !prevTxt.endsWith(' ') && !wTxt.startsWith(' ') &&
                            !wTxt.startsWith(',') && !wTxt.startsWith('.') && !wTxt.startsWith('!') &&
                            !wTxt.startsWith('?') && !wTxt.startsWith('\'') && !wTxt.startsWith('’')
                        if (needsSpace) out.append(' ')
                    }
                    out.append('<').append(formatLrcTime(wMs)).append('>').append(wTxt)
                }
                out.append('\n')
                lineCount++
            } else {
                val plainLine = unescapeXml(ANY_XML_TAG_REGEX.replace(body, ""))
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                if (plainLine.isNotEmpty()) {
                    out.append('[').append(formatLrcTime(pBeginMs)).append("] ").append(plainLine).append('\n')
                    lineCount++
                }
            }
        }
        return if (lineCount >= 3) out.toString() else null
    }

    /** Converts NetEase native YRC word-by-word format into Enhanced LRC. */
    fun yrcToEnhancedLrc(yrc: String): String? {
        if (yrc.isBlank()) return null
        val out = StringBuilder()
        var lineCount = 0
        var wordLines = 0

        for (rawLine in yrc.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith('{')) continue
            val lm = YRC_LINE_REGEX.matchEntire(trimmed) ?: continue
            val lineStartMs = lm.groupValues[1].toLongOrNull() ?: continue
            val payload = lm.groupValues[3]
            val words = YRC_WORD_REGEX.findAll(payload).toList()
            if (words.isEmpty()) continue

            val sb = StringBuilder()
            sb.append('[').append(formatLrcTime(lineStartMs)).append("] ")
            var validWords = 0
            for (wm in words) {
                val wMs = wm.groupValues[1].toLongOrNull() ?: continue
                val wTxt = wm.groupValues[3]
                if (wTxt.isEmpty()) continue
                sb.append('<').append(formatLrcTime(wMs)).append('>').append(wTxt)
                validWords++
            }
            if (validWords >= 1) {
                out.append(sb).append('\n')
                lineCount++
                if (validWords >= 2) wordLines++
            }
        }
        return if (lineCount >= 3 && wordLines >= 2) out.toString() else null
    }
}
