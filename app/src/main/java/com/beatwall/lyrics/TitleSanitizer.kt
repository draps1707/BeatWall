package com.beatwall.lyrics

import java.util.Locale

object TitleSanitizer {
    // Only strip true upload/video noise — preserve version modifiers (Live, Acoustic, Unplugged, Reprise, Slowed, Remix, Lofi)
    private val BRACKET_NOISE = Regex(
        """[\(\[\{][^\(\[\{\)\]\}]*?(?:official|music\s*video|lyric\s*video|lyrical|video\s*song|full\s*video|audio|lyrics?|mv|hd|4k|8k|remaster(?:ed)?|visualizer|full\s*song|jukebox|odia\s*song|telugu\s*song|tamil\s*song|bengali\s*song|sanskrit|full\s*bhajan|from\s+["']?[^)\]}]+["']?)[^\(\[\{\)\]\}]*?[\)\]\}]""",
        RegexOption.IGNORE_CASE
    )
    private val EMPTY_BRACKETS = Regex("""\(\s*\)|\[\s*\]|\{\s*\}""")
    private val ALBUM_NOISE = Regex(
        """[\(\[\{][^\)\]\}]*?(?:original\s*motion\s*picture|soundtrack|deluxe|expanded|anniversary|remaster(?:ed)?|edition|single|ep)[^\)\]\}]*?[\)\]\}]|\s*-\s*(?:single|ep)$""",
        RegexOption.IGNORE_CASE
    )
    private val VERSION_MODIFIER_REGEX = Regex(
        """\b(unplugged|acoustic|reprise|slowed|sped\s*up|remix|lo-?fi|live|female\s*version|male\s*version|mashup|instrumental|karaoke|8d|cover)\b""",
        RegexOption.IGNORE_CASE
    )
    private val PIPE_SUFFIX = Regex("""\s*[\|\u2014]\s*.*$""")
    // BeatWall v26.7: Strip en-dash / hyphen soundtrack & edition suffixes ("Kalank – Title Track", "Tum Se Mil Ke – Reimagined", "Kitni Haseen – Trending Version")
    private val DASH_NOISE_SUFFIX = Regex(
        """\s+[\u2013\u2014\-]\s+(?:title\s*track|reimagined|trending\s*version|trending|from\s+.*|original\s+.*|ost|theme\s*song|full\s*song|sad\s*version|female\s*version|male\s*version|duet\s*version|radio\s*edit|single\s*version|album\s*version|club\s*mix|extended\s*mix|bonus\s*track|deluxe\s*edition|motion\s*picture.*|version.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val SMART_SHUFFLE_SUFFIX = Regex("""\s*[•·]\s*From\s+.*$""", RegexOption.IGNORE_CASE)
    private val FEAT_SUFFIX = Regex("""\s+(?:feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    private val TOPIC_VEVO = Regex("""(\s*-\s*Topic$|VEVO$)""", RegexOption.IGNORE_CASE)
    private val ARTIST_SPLIT = Regex("""\s*(?:,|&|;|/|(?:\s+(?:x|with|feat\.?|ft\.?|featuring)\s+))\s*""", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE = Regex("""\s{2,}""")

    private val GENERIC_CHANNEL_KEYWORDS = listOf(
        "t-series", "sony", "zee", "records", "saregama", "yrf", "yash raj",
        "tips", "dharma", "speed", "coke studio", "vevo", "official",
        "films", "entertainment", "studios", "jukebox", "vibes", "lyrics", "music",
        "tarang", "amara muzik", "sarthak", "svf", "eskay", "surinder",
        "aditya", "lahari", "mango", "think music", "junglee", "shemaroo", "rajshri"
    )

    data class CleanTrack(
        val title: String,
        val artist: String,
        val versionTag: String = "",
        val allArtists: List<String> = emptyList()
    )

    private val FROM_MOVIE_REGEX = Regex("""\bfrom\s+["'“”]?([^"')\]]{2,45})["'“”]?""", RegexOption.IGNORE_CASE)

    fun extractMovieFromTitle(raw: String): String {
        val m = FROM_MOVIE_REGEX.find(raw) ?: return ""
        return m.groupValues[1].trim().replace(MULTI_SPACE, " ")
    }

    fun extractVersionTag(raw: String): String {
        val m = VERSION_MODIFIER_REGEX.find(raw) ?: return ""
        return m.groupValues[1].lowercase(Locale.US).replace(Regex("""[\s-]+"""), "")
    }

    fun cleanAlbum(rawAlbum: String): String {
        if (rawAlbum.isBlank()) return ""
        return rawAlbum
            .replace(ALBUM_NOISE, "")
            .replace(PIPE_SUFFIX, "")
            .replace(Regex("""\s+([\)\]\}])"""), "$1")
            .replace(MULTI_SPACE, " ")
            .trim()
    }

    fun clean(rawTitle: String, rawArtist: String): CleanTrack {
        val versionTag = extractVersionTag(rawTitle)

        var title = rawTitle
        repeat(3) {
            val next = title.replace(BRACKET_NOISE, "").replace(EMPTY_BRACKETS, "")
            if (next == title) return@repeat
            title = next
        }
        title = title
            .replace(PIPE_SUFFIX, "")
            .replace(DASH_NOISE_SUFFIX, "")
            .replace(FEAT_SUFFIX, "")
            .replace(EMPTY_BRACKETS, "")
            .replace(MULTI_SPACE, " ")
            .trim()
        // Strip any orphan unbalanced trailing/leading brackets (e.g. stray ')' from malformed source tags)
        title = stripUnbalancedBrackets(title)

        var artist = rawArtist
            .replace(SMART_SHUFFLE_SUFFIX, "")
            .replace(TOPIC_VEVO, "")
            .replace(FEAT_SUFFIX, "")
            .replace(MULTI_SPACE, " ")
            .trim()

        val artistLower = artist.lowercase(Locale.US)
        val isGenericChannel = artist.isEmpty() || GENERIC_CHANNEL_KEYWORDS.any { artistLower.contains(it) }

        if (isGenericChannel && title.contains(" - ")) {
            val parts = title.split(" - ", limit = 2)
            val left = parts[0].trim()
            val right = parts[1].trim()
            if (left.isNotEmpty() && right.isNotEmpty()) {
                artist = left
                title = right
            }
        }

        val finalTitle = title.ifEmpty { rawTitle.trim() }
        val finalArtist = artist.ifEmpty { rawArtist.trim() }
        val allArtists = finalArtist
            .split(ARTIST_SPLIT)
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinctBy { it.lowercase(Locale.US) }

        return CleanTrack(
            title = finalTitle,
            artist = finalArtist,
            versionTag = versionTag,
            allArtists = allArtists
        )
    }

    private fun stripUnbalancedBrackets(input: String): String {
        var s = input.trim()
        val pairs = listOf('(' to ')', '[' to ']', '{' to '}')
        for ((openCh, closeCh) in pairs) {
            val opens = s.count { it == openCh }
            val closes = s.count { it == closeCh }
            if (closes > opens) {
                var extra = closes - opens
                val sb = StringBuilder(s.length)
                var depth = 0
                for (ch in s) {
                    if (ch == openCh) {
                        depth++
                        sb.append(ch)
                    } else if (ch == closeCh) {
                        if (depth > 0) {
                            depth--
                            sb.append(ch)
                        } else if (extra > 0) {
                            extra--
                        }
                    } else {
                        sb.append(ch)
                    }
                }
                s = sb.toString()
            } else if (opens > closes) {
                var extra = opens - closes
                val sb = StringBuilder(s.length)
                for (i in s.lastIndex downTo 0) {
                    val ch = s[i]
                    if (ch == openCh && extra > 0) {
                        extra--
                    } else {
                        sb.append(ch)
                    }
                }
                s = sb.reverse().toString()
            }
        }
        return s.replace(MULTI_SPACE, " ").trim()
    }

    /**
     * BeatWall v28.2 — Generates clean alternate search titles for Indian, Odia, South, and Sanskrit Stotram tracks
     * (strips subtitles after ':' / '–' / '-', removes leading 'Shri'/'Om', and swaps common transliteration pairs).
     */
    fun generateAlternateTitles(title: String): List<String> {
        val base = title.trim()
        if (base.isBlank()) return emptyList()
        val out = LinkedHashSet<String>()

        // 1. Strip subtitle after colon or dash (e.g. "Bhasma Stuti – Ash of Truth" -> "Bhasma Stuti")
        val beforeSep = base.split(Regex("""\s*[:\u2013\u2014]\s*|\s+-\s+"""), limit = 2).firstOrNull().orEmpty().trim()
        if (beforeSep.length >= 3 && !beforeSep.equals(base, ignoreCase = true)) {
            out.add(beforeSep)
        }

        // 2. Strip leading honorifics ("Shri Hanuman Chalisa" -> "Hanuman Chalisa")
        val noHonorific = base.replace(Regex("""^(?:shri|sri|shree|om)\s+""", RegexOption.IGNORE_CASE), "").trim()
        if (noHonorific.length >= 3 && !noHonorific.equals(base, ignoreCase = true)) {
            out.add(noHonorific)
        }

        // 3. Common Indian / Sanskrit transliteration variants
        var swapped = base
        val swaps = listOf(
            Regex("""\bShiva\b""", RegexOption.IGNORE_CASE) to "Shiv",
            Regex("""\bShiv\b""", RegexOption.IGNORE_CASE) to "Shiva",
            Regex("""\bGanesha\b""", RegexOption.IGNORE_CASE) to "Ganesh",
            Regex("""\bGanesh\b""", RegexOption.IGNORE_CASE) to "Ganesha",
            Regex("""\bTandava\b""", RegexOption.IGNORE_CASE) to "Tandav",
            Regex("""\bTandav\b""", RegexOption.IGNORE_CASE) to "Tandava",
            Regex("""\bStotram\b""", RegexOption.IGNORE_CASE) to "Stotra",
            Regex("""\bRudrashtaka\b""", RegexOption.IGNORE_CASE) to "Rudrashtakam",
            Regex("""\bAarti\b""", RegexOption.IGNORE_CASE) to "Arti",
            Regex("""\bShree\b""", RegexOption.IGNORE_CASE) to "Shri"
        )
        for ((rx, rep) in swaps) {
            if (rx.containsMatchIn(base)) {
                val cand = rx.replace(base, rep).trim()
                if (!cand.equals(base, ignoreCase = true)) {
                    swapped = cand
                    out.add(cand)
                    break
                }
            }
        }
        if (swapped != base && noHonorific != base) {
            val combo = swapped.replace(Regex("""^(?:shri|sri|shree|om)\s+""", RegexOption.IGNORE_CASE), "").trim()
            if (combo.length >= 3 && !combo.equals(base, ignoreCase = true)) out.add(combo)
        }

        return out.toList().take(3)
    }
}
