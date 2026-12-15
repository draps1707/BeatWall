package com.beatwall.lyrics

import java.util.Locale

enum class InstrumentalStyle {
    GENERAL,
    INDIAN_CLASSICAL,
    SANSKRIT_DEVOTIONAL,
    WESTERN_CLASSICAL
}

data class ClassicalMood(
    val style: InstrumentalStyle,
    val badgeLabel: String = "",
    val moodTintColor: Int = 0
)

/**
 * BeatWall v20.7 — Zero-allocation Indian & Western Classical Music Classifier
 *
 * Detects Hindustani / Carnatic ragas & instruments (switching to Concentric Resonance Ripples +
 * subtle Raga prahar mood tint) and Western Classical concertos/symphonies/piano works
 * (switching to Concert Hall Flowing Silk Ribbons).
 */
object ClassicalMoodDetector {

    private data class RagaInfo(val key: String, val label: String, val tintColor: Int)

    private val RAGAS = listOf(
        // Morning / Dawn (warm saffron & sunrise gold)
        RagaInfo("bhairav", "Raag Bhairav · Dawn", 0xFFF59E0B.toInt()),
        RagaInfo("bhairavi", "Raag Bhairavi · Morning", 0xFFFBBF24.toInt()),
        RagaInfo("ahir bhairav", "Raag Ahir Bhairav · Dawn", 0xFFF59E0B.toInt()),
        RagaInfo("todi", "Raag Todi · Morning", 0xFFFB923C.toInt()),
        RagaInfo("asavari", "Raag Asavari · Morning", 0xFFFBBF24.toInt()),
        RagaInfo("lalit", "Raag Lalit · Pre-Dawn", 0xFFC084FC.toInt()),
        // Afternoon (golden amber & serene ochre)
        RagaInfo("bhimpalasi", "Raag Bhimpalasi · Afternoon", 0xFFFACC15.toInt()),
        RagaInfo("multani", "Raag Multani · Afternoon", 0xFFEAB308.toInt()),
        RagaInfo("sarang", "Raag Sarang · Midday", 0xFFFDE047.toInt()),
        RagaInfo("shree", "Raag Shree · Dusk", 0xFFF97316.toInt()),
        RagaInfo("marwa", "Raag Marwa · Sunset", 0xFFEA580C.toInt()),
        RagaInfo("puriya", "Raag Puriya · Twilight", 0xFFFB7185.toInt()),
        // Evening (deep royal indigo & warm gold)
        RagaInfo("yaman", "Raag Yaman · Evening", 0xFF818CF8.toInt()),
        RagaInfo("kalyan", "Raag Kalyan · Evening", 0xFF818CF8.toInt()),
        RagaInfo("bhoopali", "Raag Bhoopali · Evening", 0xFFA78BFA.toInt()),
        RagaInfo("bhupali", "Raag Bhupali · Evening", 0xFFA78BFA.toInt()),
        RagaInfo("hamsadhwani", "Raag Hamsadhwani · Evening", 0xFFF59E0B.toInt()),
        RagaInfo("desh", "Raag Desh · Evening", 0xFF38BDF8.toInt()),
        RagaInfo("pahadi", "Raag Pahadi · Dusk", 0xFF60A5FA.toInt()),
        RagaInfo("shivranjani", "Raag Shivranjani · Evening", 0xFFC084FC.toInt()),
        RagaInfo("charukeshi", "Raag Charukeshi · Evening", 0xFFA78BFA.toInt()),
        RagaInfo("khamaj", "Raag Khamaj · Night", 0xFFF472B6.toInt()),
        RagaInfo("tilak kamod", "Raag Tilak Kamod · Night", 0xFF818CF8.toInt()),
        // Late Night (cool moonlit silver-blue & sapphire)
        RagaInfo("darbari", "Raag Darbari · Midnight", 0xFF6366F1.toInt()),
        RagaInfo("malkauns", "Raag Malkauns · Midnight", 0xFF7C3AED.toInt()),
        RagaInfo("bageshri", "Raag Bageshri · Midnight", 0xFF60A5FA.toInt()),
        RagaInfo("bihag", "Raag Bihag · Late Night", 0xFF93C5FD.toInt()),
        RagaInfo("jog", "Raag Jog · Late Night", 0xFF818CF8.toInt()),
        RagaInfo("kafi", "Raag Kafi · Night", 0xFF38BDF8.toInt()),
        RagaInfo("chandrakauns", "Raag Chandrakauns · Moonlit", 0xFFBAE6FD.toInt()),
        // Monsoon (emerald teal & rain silver)
        RagaInfo("malhar", "Raag Malhar · Monsoon", 0xFF34D399.toInt()),
        RagaInfo("megh", "Raag Megh · Monsoon", 0xFF2DD4BF.toInt())
    )

    private val INDIAN_KEYWORDS = listOf(
        "raag", "raga", "ragam", "sitar", "bansuri", "tabla", "sarod", "santoor",
        "veena", "shehnai", "sarangi", "mridangam", "tanpura", "pakhawaj", "flute",
        "carnatic", "hindustani", "alaap", "alap", "jhala", "thumri", "dhrupad",
        "khayal", "jugalbandi", "teentaal", "ektaal", "jhaptaal", "tarana",
        "ravi shankar", "hariprasad chaurasia", "zakir hussain", "shivkumar sharma",
        "vilayat khan", "bismillah khan", "nikhil banerjee", "bhimsen joshi",
        "kishori amonkar", "kaushiki chakraborty", "anoushka shankar", "amjad ali khan",
        "rashid khan", "jasraj", "balamuralikrishna", "l. subramaniam", "shashank subramanyam",
        "niladri kumar", "rahul sharma", "rakesh chaurasia", "ronu majumdar", "pandit ", "ustad ",
        "odissi", "mardala", "himalaya", "himalayas", "peaceful indian"
    )

    private val GURBANI_KEYWORDS = listOf(
        "bhai", "ragi", "hazuri", "shabad", "gurbani", "waheguru", "satnam",
        "nanak", "japji", "rehras", "sukhmani", "jawaddi", "darbar sahib",
        "jagat jalanda", "pawat raliya"
    )

    private val DEVOTIONAL_KEYWORDS = listOf(
        "mantra", "stotram", "stotra", "bhajan", "kirtan", "ashtakam", "sanskrit",
        "ashtottaram", "ashtothram", "aarti", "arti", "chalisa", "suprabhatam", "kavacham",
        "sahasranamam", "shloka", "sloka", "stuti", "namavali", "vedic", "veda", "upanishad",
        "gayatri", "rudram", "shiv tandav", "shiva tandava", "hanuman", "vishnu", "lalita",
        "mahishasura", "om namah", "shanti", "om-official", "buddha", "meditation",
        "vakratunda", "mahakaya", "vasudev", "vasudevaye", "vasudevaya", "paramatman",
        "paramatmane", "kavan so kaj", "govinda", "govind", "narayan", "narayana", "shankar",
        "shankara", "bholenath", "ganpati", "ganapati", "ganesha", "krishnaye", "krishnaya",
        "mahadev", "shiva", "shiv", "ram", "rama", "achyutam", "keshavam", "damodara",
        "radhe", "radha", "krishna", "sai ram", "jagannath", "durga", "lakshmi", "saraswati",
        "shantakaram", "bhujagashayanam", "spiritual", "neelasaila", "nilasaila", "tarini",
        "bhikari bal", "namita agrawal", "subramanya", "murugan", "mahaganapati",
        "rhinmochan", "brahmakumaris", "prabhu", "ishwar", "devotional", "vandana", "prarthana"
    )

    private val WESTERN_FORMS = listOf(
        "nocturne" to "Nocturne",
        "symphony" to "Symphony",
        "concerto" to "Concerto",
        "sonata" to "Sonata",
        "prelude" to "Prelude",
        "etude" to "Étude",
        "étude" to "Étude",
        "waltz" to "Waltz",
        "adagio" to "Adagio",
        "allegro" to "Allegro",
        "andante" to "Andante",
        "largo" to "Largo",
        "requiem" to "Requiem",
        "quartet" to "String Quartet",
        "cello suite" to "Cello Suite",
        "serenade" to "Serenade",
        "rhapsody" to "Rhapsody",
        "canon in d" to "Baroque Canon",
        "clair de lune" to "Impressionist Piano",
        "four seasons" to "Baroque Concerto",
        "moonlight" to "Piano Sonata"
    )

    private val WESTERN_COMPOSERS = listOf(
        "mozart", "beethoven", "bach", "chopin", "vivaldi", "debussy", "tchaikovsky",
        "mahler", "brahms", "schubert", "liszt", "rachmaninoff", "rachmaninov",
        "handel", "haydn", "satie", "paganini", "dvorak", "dvořák", "elgar",
        "holst", "ravel", "stravinsky", "prokofiev", "shostakovich", "mendelssohn",
        "schumann", "verdi", "puccini", "wagner", "sibelius", "grieg", "saint-saens",
        "ludovico einaudi", "max richter", "olafur arnalds", "ólafur arnalds",
        "yiruma", "yo-yo ma", "itzhak perlman", "lang lang", "hilary hahn",
        "philharmonic", "symphony orchestra", "chamber orchestra", "bwv ", "op. ", "k. "
    )

    private val NON_CLASSICAL_EXCLUSIONS = listOf(
        "dj", "clubbing", "trance", "remix", "mashup", "speed up", "sped up", "slowed",
        "lofi", "lo-fi", "edm", "bass boosted", "trap", "rap", "hip hop", "hip-hop",
        "bhajan club"
    )

    private val CLASSICAL_CONTEXT_HINTS = listOf(
        "raag", "raga", "ragam", "sitar", "bansuri", "flute", "tabla", "sarod", "santoor",
        "veena", "shehnai", "sarangi", "mridangam", "tanpura", "carnatic", "hindustani",
        "classical", "instrumental", "alaap", "alap", "thumri", "dhrupad", "khayal",
        "pandit", "ustad", "vidwan"
    )

    private fun containsWholeWord(hay: String, word: String): Boolean {
        var idx = hay.indexOf(word)
        while (idx >= 0) {
            val leftOk = idx == 0 || !hay[idx - 1].isLetterOrDigit()
            val end = idx + word.length
            val rightOk = end == hay.length || !hay[end].isLetterOrDigit()
            if (leftOk && rightOk) return true
            idx = hay.indexOf(word, idx + 1)
        }
        return false
    }

    fun detect(title: String, artist: String, artistGenres: Set<String> = emptySet()): ClassicalMood {
        val titleLow = title.lowercase(Locale.US)
        val genreJoined = if (artistGenres.isNotEmpty()) artistGenres.joinToString(" ").lowercase(Locale.US) else ""
        val hay = "$titleLow ${artist.lowercase(Locale.US)} $genreJoined"

        // Never classify DJ / Clubbing / Trance / Remix / Stotram / Chalisa tracks as Indian Classical Ragas
        if (NON_CLASSICAL_EXCLUSIONS.any { containsWholeWord(hay, it) }) {
            return ClassicalMood(InstrumentalStyle.GENERAL)
        }

        val hasClassicalContext = CLASSICAL_CONTEXT_HINTS.any { containsWholeWord(hay, it) }

        // 1. Check specific Indian Ragas (whole-word in title, or with classical context so singer names like 'Megha' never misfire)
        for (r in RAGAS) {
            val inTitle = containsWholeWord(titleLow, r.key)
            val isUnambiguousRaga = r.key.length >= 7 // e.g. bhimpalasi, shivranjani, chandrakauns, hamsadhwani
            if ((inTitle && (hasClassicalContext || isUnambiguousRaga)) ||
                (hasClassicalContext && containsWholeWord(hay, r.key))
            ) {
                return ClassicalMood(
                    style = InstrumentalStyle.INDIAN_CLASSICAL,
                    badgeLabel = r.label,
                    moodTintColor = r.tintColor
                )
            }
        }

        // 1b. Sanskrit Devotional, Stotrams, Mantras & Sacred Chants (Golden Temple Light atmosphere)
        if (GURBANI_KEYWORDS.any { containsWholeWord(hay, it.trim()) }) {
            return ClassicalMood(
                style = InstrumentalStyle.SANSKRIT_DEVOTIONAL,
                badgeLabel = "Gurbani Kirtan",
                moodTintColor = 0xFFF59E0B.toInt()
            )
        }

        if (hay.contains("संस्कृत") || DEVOTIONAL_KEYWORDS.any { containsWholeWord(hay, it.trim()) }) {
            val isOdiaDev = hay.contains("neelasaila") || hay.contains("nilasaila") ||
                hay.contains("jagannath") || hay.contains("tarini") || hay.contains("bhikari bal")
            val devLabel = if (isOdiaDev) "Devotional Bhajan" else "Sanskrit Devotional"
            return ClassicalMood(
                style = InstrumentalStyle.SANSKRIT_DEVOTIONAL,
                badgeLabel = devLabel,
                moodTintColor = 0xFFF59E0B.toInt()
            )
        }

        // 2. General Indian Classical instruments & maestros (whole-word)
        if (INDIAN_KEYWORDS.any { containsWholeWord(hay, it.trim()) }) {
            val instBadge = when {
                hay.contains("sitar") -> "Indian Classical · Sitar"
                hay.contains("bansuri") || hay.contains("flute") -> "Indian Classical · Bansuri"
                hay.contains("tabla") -> "Indian Classical · Tabla"
                hay.contains("santoor") -> "Indian Classical · Santoor"
                hay.contains("sarod") -> "Indian Classical · Sarod"
                hay.contains("veena") -> "Indian Classical · Veena"
                hay.contains("shehnai") -> "Indian Classical · Shehnai"
                hay.contains("carnatic") -> "Carnatic Classical"
                else -> "Indian Classical"
            }
            return ClassicalMood(
                style = InstrumentalStyle.INDIAN_CLASSICAL,
                badgeLabel = instBadge,
                moodTintColor = 0xFFF59E0B.toInt()
            )
        }

        // 3. Western Classical forms & composers
        val matchedForm = WESTERN_FORMS.firstOrNull { containsWholeWord(hay, it.first) }
        val isWesternComposer = WESTERN_COMPOSERS.any { containsWholeWord(hay, it) }
        if (matchedForm != null || isWesternComposer) {
            val badge = matchedForm?.second ?: "Western Classical"
            return ClassicalMood(
                style = InstrumentalStyle.WESTERN_CLASSICAL,
                badgeLabel = badge,
                moodTintColor = 0xFF93C5FD.toInt()
            )
        }

        // 4. Spotify real artist genres[] fallback (catches tracks whose title lacks keywords)
        if (genreJoined.isNotBlank()) {
            when {
                genreJoined.contains("hindustani") || genreJoined.contains("carnatic") ||
                    genreJoined.contains("indian classical") || genreJoined.contains("sitar") ||
                    genreJoined.contains("bansuri") || genreJoined.contains("tabla") ->
                    return ClassicalMood(InstrumentalStyle.INDIAN_CLASSICAL, "Indian Classical", 0xFFF59E0B.toInt())
                genreJoined.contains("bhajan") || genreJoined.contains("devotional") ||
                    genreJoined.contains("kirtan") || genreJoined.contains("mantra") ->
                    return ClassicalMood(InstrumentalStyle.SANSKRIT_DEVOTIONAL, "Sacred Devotional", 0xFFF59E0B.toInt())
                genreJoined.contains("classical") || genreJoined.contains("orchestra") ||
                    genreJoined.contains("baroque") || genreJoined.contains("romantic era") ||
                    genreJoined.contains("chamber") ->
                    return ClassicalMood(InstrumentalStyle.WESTERN_CLASSICAL, "Western Classical", 0xFF93C5FD.toInt())
            }
        }

        return ClassicalMood(InstrumentalStyle.GENERAL)
    }
}
