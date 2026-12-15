package com.beatwall.lyrics

data class LyricWord(
    val timeMs: Long,
    val startChar: Int,
    val endChar: Int
)

data class LyricLine(
    val timeMs: Long,
    val text: String,
    val isInterlude: Boolean = false,
    val words: List<LyricWord> = emptyList()
)

object LrcParser {
    private val TIMESTAMP_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?]""")
    private val WORD_TIMESTAMP_REGEX = Regex("""<(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?>""")
    private val META_TAG_REGEX = Regex("""^\[(?:ti|ar|al|au|length|by|offset|re|ve):.*]$""", RegexOption.IGNORE_CASE)
    private val OFFSET_TAG_REGEX = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)
    private val SYMBOL_ONLY_REGEX = Regex("""^[\s♪♫•·.\-_*~]+$""")
    private val MULTI_SPACE_REGEX = Regex("""\s{2,}""")
    private const val INTRO_GAP_MS = 7000L
    private const val INTERLUDE_GAP_MS = 10500L

    private fun parseFracMs(fracStr: String): Long = when (fracStr.length) {
        0 -> 0L
        1 -> fracStr.toLong() * 100L
        2 -> fracStr.toLong() * 10L
        else -> fracStr.substring(0, 3).toLong()
    }

    fun isMostlyLatin(text: String): Boolean {
        var latin = 0
        var nonLatin = 0
        for (ch in text) {
            if (!ch.isLetter()) continue
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch.code in 0x00C0..0x024F) {
                latin++
            } else {
                nonLatin++
            }
        }
        return latin > 0 && latin >= nonLatin
    }

    fun hasNonLatinLetters(text: String): Boolean {
        for (ch in text) {
            if (!ch.isLetter()) continue
            if (ch !in 'A'..'Z' && ch !in 'a'..'z' && ch.code !in 0x00C0..0x024F) return true
        }
        return false
    }

    /**
     * Parses Enhanced LRC inline word timestamps (<mm:ss.xx>) into clean display text + per-word timing spans.
     */
    private fun extractEnhancedWords(rawBody: String, offsetMs: Long): Pair<String, List<LyricWord>> {
        val wordMatches = WORD_TIMESTAMP_REGEX.findAll(rawBody).toList()
        if (wordMatches.isEmpty()) {
            val clean = rawBody.replace(MULTI_SPACE_REGEX, " ").trim()
            return clean to emptyList()
        }

        val sb = StringBuilder(rawBody.length)
        val words = ArrayList<LyricWord>(wordMatches.size)
        var cursor = 0

        // Preserve any leading text before the first <mm:ss.xx>
        val firstStart = wordMatches.first().range.first
        if (firstStart > 0) {
            val prefix = rawBody.substring(0, firstStart).replace(MULTI_SPACE_REGEX, " ").trimStart()
            sb.append(prefix)
        }

        for (i in wordMatches.indices) {
            val m = wordMatches[i]
            val min = m.groupValues[1].toLongOrNull() ?: 0L
            val sec = m.groupValues[2].toLongOrNull() ?: 0L
            val ms = parseFracMs(m.groupValues[3])
            val tMs = (min * 60_000L + sec * 1_000L + ms - offsetMs).coerceAtLeast(0L)

            val segStart = m.range.last + 1
            val segEnd = if (i + 1 < wordMatches.size) wordMatches[i + 1].range.first else rawBody.length
            val seg = rawBody.substring(segStart, segEnd).replace(MULTI_SPACE_REGEX, " ")
            val charStart = sb.length
            sb.append(seg)
            val charEnd = sb.length
            if (charEnd > charStart) {
                words.add(LyricWord(tMs, charStart, charEnd))
            }
            cursor = segEnd
        }

        val cleanText = sb.toString().trim()
        val trimmedWords = words.map {
            LyricWord(
                timeMs = it.timeMs,
                startChar = it.startChar.coerceIn(0, cleanText.length),
                endChar = it.endChar.coerceIn(0, cleanText.length)
            )
        }.filter { it.endChar > it.startChar }

        return cleanText to trimmedWords
    }

    fun parse(
        rawLrc: String?,
        durationMs: Long = 0L,
        scriptPref: LyricScriptPref = LyricScriptPref.AUTO
    ): List<LyricLine> {
        if (rawLrc.isNullOrBlank()) return emptyList()

        val rawLines = rawLrc.lines()
        var offsetMs = 0L
        for (rawLine in rawLines) {
            val offsetMatch = OFFSET_TAG_REGEX.matchEntire(rawLine.trim())
            if (offsetMatch != null) {
                offsetMs = (offsetMatch.groupValues[1].toLongOrNull() ?: 0L).coerceIn(-10_000L, 10_000L)
                break
            }
        }

        val parsed = mutableListOf<LyricLine>()
        for (rawLine in rawLines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            if (OFFSET_TAG_REGEX.matches(trimmed) || META_TAG_REGEX.matches(trimmed)) continue

            val matches = TIMESTAMP_REGEX.findAll(trimmed).toList()
            if (matches.isEmpty()) continue

            val rawBody = TIMESTAMP_REGEX.replace(trimmed, "")
            val (text, words) = extractEnhancedWords(rawBody, offsetMs)
            val isBlankOrSymbol = text.isEmpty() || SYMBOL_ONLY_REGEX.matches(text)

            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: continue
                val sec = m.groupValues[2].toLongOrNull() ?: continue
                val ms = parseFracMs(m.groupValues[3])
                val timeMs = (min * 60_000L + sec * 1_000L + ms - offsetMs).coerceAtLeast(0L)
                parsed.add(
                    LyricLine(
                        timeMs = timeMs,
                        text = if (isBlankOrSymbol) "• • •" else text,
                        isInterlude = isBlankOrSymbol,
                        words = if (isBlankOrSymbol || matches.size > 1) emptyList() else words
                    )
                )
            }
        }

        if (parsed.isEmpty() || parsed.none { !it.isInterlude }) return emptyList()
        parsed.sortBy { it.timeMs }

        val result = ArrayList<LyricLine>(parsed.size + 32)
        var coveredUntilMs = -1L
        fun addDiagonalInterludeRows(startMs: Long, endMs: Long) {
            val span = (endMs - startMs).coerceAtLeast(1000L)
            // Intentional scrolling diagonal ♪ ♫ rows during long intros/breaks, cleanly capped at 2..12
            val rows = ((span + 1600L) / 3600L).toInt().coerceIn(2, 12)
            val step = span / rows
            for (r in 0 until rows) {
                result.add(LyricLine(startMs + r * step, "• • •", isInterlude = true))
            }
            if (endMs > coveredUntilMs) coveredUntilMs = endMs
        }

        if (!parsed.first().isInterlude && parsed.first().timeMs > INTRO_GAP_MS) {
            addDiagonalInterludeRows(0L, parsed.first().timeMs)
        }

        for (i in parsed.indices) {
            val curr = parsed[i]
            if (result.isNotEmpty() && kotlin.math.abs(result.last().timeMs - curr.timeMs) <= 40L) {
                val prev = result.last()
                if (prev.isInterlude && !curr.isInterlude) {
                    result[result.lastIndex] = curr
                } else if (!prev.isInterlude && !curr.isInterlude) {
                    // Smart Script Selection when dual-language lines share a timestamp (e.g., Devanagari + Hinglish)
                    val replaceWithCurr = when (scriptPref) {
                        LyricScriptPref.ROMANIZED -> isMostlyLatin(curr.text) && !isMostlyLatin(prev.text)
                        LyricScriptPref.NATIVE -> hasNonLatinLetters(curr.text) && !hasNonLatinLetters(prev.text)
                        LyricScriptPref.AUTO -> false
                    }
                    if (replaceWithCurr) {
                        result[result.lastIndex] = curr
                    }
                }
                continue
            }

            if (curr.isInterlude) {
                if (curr.timeMs < coveredUntilMs) continue
                val nextReal = parsed.drop(i + 1).firstOrNull { !it.isInterlude }
                if (nextReal != null) {
                    val span = nextReal.timeMs - curr.timeMs
                    if (span >= 7000L) {
                        addDiagonalInterludeRows(curr.timeMs, nextReal.timeMs)
                    }
                } else if (durationMs > 0L && durationMs - curr.timeMs >= 7000L) {
                    addDiagonalInterludeRows(curr.timeMs, durationMs)
                }
                continue
            }

            if (result.isNotEmpty() && !result.last().isInterlude) {
                val gap = curr.timeMs - result.last().timeMs
                if (gap > INTERLUDE_GAP_MS) {
                    addDiagonalInterludeRows(result.last().timeMs + 3500L, curr.timeMs)
                }
            }
            result.add(curr)
        }

        if (durationMs > 0L && result.isNotEmpty() && !result.last().isInterlude) {
            val outroStart = result.last().timeMs + 3500L
            if (durationMs - outroStart >= 7000L) {
                addDiagonalInterludeRows(outroStart, durationMs)
            }
        }

        return result
    }

    /**
     * Exact word-by-word karaoke sweep fraction (0..1) when Enhanced LRC word timestamps are present,
     * falling back cleanly to smooth line-level interpolation otherwise.
     */
    fun computeSweepFraction(line: LyricLine, posMs: Long, lineDurMs: Long): Float {
        val words = line.words
        val totalChars = line.text.length.coerceAtLeast(1).toFloat()
        if (words.size >= 2) {
            if (posMs <= words.first().timeMs) return 0f
            for (i in words.indices) {
                val w = words[i]
                val nextTime = if (i + 1 < words.size) words[i + 1].timeMs else (line.timeMs + lineDurMs)
                if (posMs < nextTime || i == words.lastIndex) {
                    val span = (nextTime - w.timeMs).coerceAtLeast(80L)
                    val localFrac = ((posMs - w.timeMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                    val charPos = w.startChar + (w.endChar - w.startChar) * localFrac
                    return (charPos / totalChars).coerceIn(0f, 1f)
                }
            }
            return 1f
        }
        // BeatWall v28.7 — Syllable, Matra & Breath-Aware Vocal Pacing for standard line-level LRC:
        // Holds longer on open vowels/Indic matras, collapses virama/halant conjuncts into one syllable,
        // pauses naturally at punctuation, and eases gently on the final sung syllable.
        val lin = ((posMs - line.timeMs).toFloat() / (lineDurMs * 0.93f)).coerceIn(0f, 1f)
        val raw = if (lin <= 0.78f) lin else 0.78f + ((lin - 0.78f) / 0.22f).let { t -> 1f - (1f - t) * (1f - t) } * 0.22f
        val text = line.text
        if (text.length < 4) return raw
        fun charVocalWeight(ch: Char): Float = when {
            ch == ',' || ch == ';' || ch == '।' || ch == '—' || ch == '-' -> 2.8f
            ch.isWhitespace() -> 1.35f
            // Devanagari & Odia virama/halant -> near-zero so conjuncts sweep as one smooth syllable
            ch == '\u094D' || ch == '\u0B4D' -> 0.15f
            // Held long vowel matras (Devanagari + Odia) & English open vowels
            ch in "\u093E\u0940\u0942\u0947\u0948\u094B\u094C\u0B3E\u0B40\u0B42\u0B47\u0B48\u0B4B\u0B4CaeiouAEIOU" -> 1.32f
            else -> 0.96f
        }
        var totalWeight = 0f
        for (i in text.indices) totalWeight += charVocalWeight(text[i])
        if (totalWeight <= 0f) return raw
        val targetWeight = raw * totalWeight
        var acc = 0f
        for (i in text.indices) {
            val w = charVocalWeight(text[i])
            if (acc + w >= targetWeight) {
                val fracInChar = ((targetWeight - acc) / w).coerceIn(0f, 1f)
                return ((i + fracInChar) / totalChars).coerceIn(0f, 1f)
            }
            acc += w
        }
        return 1f
    }

    fun findLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        if (positionMs < lines[0].timeMs) return -1

        var low = 0
        var high = lines.lastIndex
        var ans = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                ans = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return ans
    }
}
