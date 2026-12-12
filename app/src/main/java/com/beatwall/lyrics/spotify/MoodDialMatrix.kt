package com.beatwall.lyrics.spotify

import android.app.NotificationManager
import android.content.Context
import com.beatwall.lyrics.ListeningPulseStore
import com.beatwall.lyrics.LocationStore
import com.beatwall.lyrics.SkyWeather
import com.beatwall.lyrics.WeatherClient
import java.security.SecureRandom
import java.util.Calendar

enum class MoodPreset(val id: String, val label: String, val shortLabel: String) {
    AUTO_PILOT("auto_pilot", "Auto-Pilot (Now)", "Auto-Pilot"),
    ENERGETIC("energetic", "Energetic", "Energetic"),
    DJ_EDM("dj_edm", "DJ & EDM", "DJ & EDM"),
    UNPLUGGED("unplugged", "Unplugged", "Unplugged"),
    HINDI("hindi", "Hindi", "Hindi"),
    ODIA_EAST("odia_east", "Odia & East", "Odia & East"),
    ENGLISH("english", "English", "English"),
    SACRED("sacred", "Sacred", "Sacred"),
    CLASSICAL("classical", "Classical", "Classical"),
    SOOTHING("soothing", "Soothing", "Soothing");

    companion object {
        fun fromId(id: String?): MoodPreset = values().firstOrNull { it.id == id } ?: AUTO_PILOT
    }
}

enum class CircadianWindow(val label: String, val allowLongPieces: Boolean) {
    DAWN_WAKEUP("Dawn", true),
    MORNING_FOCUS("Morning", true),
    AFTERNOON_CRUISE("Afternoon", false),
    EVENING_SURGE("Evening", false),
    TWILIGHT_UNPLUGGED("Twilight", false),
    SLEEP_SANCTUARY("Sleep Safe", true)
}

enum class PacingArc {
    STEADY_FLOW,
    SUNRISE_BUILD,
    SUNSET_WINDDOWN,
    CONTRAST_WAVES,
    PURE_CHAOS
}

data class DiscoveryQuerySpec(
    val query: String,
    val offset: Int,
    val minPop: Int,
    val maxPop: Int,
    val allowLongPieces: Boolean,
    val orbitLabel: String,
    val eraLabel: String
)

data class MoodRollPlan(
    val preset: MoodPreset,
    val window: CircadianWindow,
    val weatherTag: String,
    val pacingArc: PacingArc,
    val queries: List<DiscoveryQuerySpec>,
    val dnaSummary: String,
    val allowLongPieces: Boolean,
    val allowRemixes: Boolean = false
)

/**
 * BeatWall v21.9 — Personalized 9-Axis Circadian & Weather Anti-Bubble Engine
 * Tailored for: Hindi/Bollywood, Odia & Odissi Classical, Sanskrit Stotrams/Mantras/Bhajans,
 * Indian & Western Classical, Telugu/Tamil/Bengali, English Motivational/Rock/Pop,
 * Acoustic/MTV Unplugged, Fusions, DJ Mixes & EDM, and Soothing Sleep-Safe Calm.
 */
object MoodDialMatrix {

    private val rng = SecureRandom()

    private val DECADES_ALL = listOf(
        "1970-1982", "1983-1993", "1994-2002", "2003-2010",
        "2011-2016", "2017-2021", "2022-2026"
    )
    private val DECADES_MODERN = listOf("2012-2017", "2018-2021", "2022-2026")

    private val SEEDS_SACRED = listOf(
        "Sanskrit stotram", "Vedic mantra chant", "Sanskrit sacred song",
        "Uma Mohan Sanskrit", "M S Subbulakshmi stotram", "Pt Jasraj bhajan",
        "Bhikari Bal Odia bhajan", "Arabinda Muduli Odia bhajan", "Namita Agrawal Odia bhajan",
        "Anup Jalota Hindi bhajan", "Hariharan bhajan", "Shankar Mahadevan stotram",
        "Sounds of Isha Sanskrit", "Shiv tandav stotram classical", "Vishnu sahasranamam"
    )

    private val SEEDS_CLASSICAL = listOf(
        "Odissi classical raga", "Bhubaneswari Mishra Odissi", "Raghunath Panigrahi Odissi",
        "Hariprasad Chaurasia bansuri", "Shivkumar Sharma santoor", "Nikhil Banerjee sitar",
        "Amjad Ali Khan sarod", "Bismillah Khan shehnai", "L Subramaniam violin",
        "M S Subbulakshmi Carnatic", "Vivaldi concerto strings", "Bach cello concerto",
        "Mozart symphony", "Beethoven piano sonata", "Tchaikovsky strings",
        "Debussy piano", "Chopin nocturne", "Ludovico Einaudi piano", "Max Richter strings"
    )

    private val SEEDS_HINDI = listOf(
        "A R Rahman Hindi melody", "Amit Trivedi Bollywood", "Pritam Bollywood deep",
        "Shankar Ehsaan Loy Hindi", "Vishal Shekhar Hindi", "Mithoon Bollywood",
        "R D Burman classic Hindi", "Salil Chowdhury Hindi", "Jatin Lalit 90s Hindi",
        "Sonu Nigam melody", "KK Bollywood song", "Shreya Ghoshal Hindi",
        "Mohit Chauhan Hindi", "Shaan Hindi melody", "Arijit Singh album cut"
    )

    private val SEEDS_ODIA_EAST = listOf(
        "Akshaya Mohanty Odia", "Prafulla Kar Odia", "Sikandar Alam Odia",
        "Human Sagar Odia melody", "Swayam Padhi Odia", "Odia modern romantic",
        "Odia evergreen melody", "Rabindra Sangeet Bengali", "Anupam Roy Bengali",
        "Nachiketa Bengali", "Ilaiyaraaja Tamil melody", "A R Rahman Tamil",
        "Harris Jayaraj Tamil", "M M Keeravani Telugu", "Devi Sri Prasad Telugu",
        "Thaman Telugu melody", "Sid Sriram Telugu Tamil"
    )

    private val SEEDS_ENGLISH = listOf(
        "English rock classic anthem", "motivational English rock pop", "Imagine Dragons rock pop",
        "Coldplay melodic rock", "Linkin Park energetic", "OneRepublic pop rock",
        "Queen classic rock", "Hans Zimmer epic motivational", "Ed Sheeran acoustic pop",
        "John Mayer acoustic", "Adele pop vocal", "The Script pop rock",
        "Fall Out Boy energetic", "Avicii melodic pop", "Sia motivational pop"
    )

    private val SEEDS_ENERGETIC = listOf(
        "motivational workout rock English", "energetic rock pop anthem", "Indian folk rock fusion",
        "Agam Carnatic rock", "Thaikkudam Bridge fusion", "Indian Ocean band",
        "Raghu Dixit energetic", "The Local Train Hindi rock", "Advaita Indian fusion",
        "A R Rahman energetic Bollywood", "Vishal Shekhar high energy", "Pritam rock Bollywood",
        "Anirudh Ravichander energetic", "Devi Sri Prasad mass upbeat", "epic orchestral motivation"
    )

    private val SEEDS_DJ_EDM = listOf(
        "progressive house EDM", "melodic EDM electronic", "Avicii Martin Garrix EDM",
        "Alan Walker electronic", "Kygo tropical house", "David Guetta dance mix",
        "Bollywood DJ remix party", "Nucleya Indian bass EDM", "Ritviz electronic fusion",
        "DJ Chetas Bollywood mix", "KSHMR Indian EDM", "electronic dance drop",
        "uplifting trance EDM", "Odia DJ remix dance"
    )

    private val SEEDS_UNPLUGGED = listOf(
        "MTV Unplugged India", "Bollywood unplugged acoustic", "Hindi acoustic guitar cover",
        "Coke Studio India acoustic", "Arijit Singh MTV Unplugged", "Pritam MTV Unplugged",
        "Shreya Ghoshal unplugged", "Papon acoustic unplugged", "When Chai Met Toast acoustic",
        "English acoustic unplugged", "MTV Unplugged rock acoustic", "Odia acoustic unplugged",
        "Tamil acoustic unplugged", "Prateek Kuhad acoustic"
    )

    private val SEEDS_SOOTHING = listOf(
        "soothing Indian flute bansuri", "peaceful Bollywood soft melody", "calm Odia soft melody",
        "Raag Yaman soothing", "Raag Darbari Kanada calm", "Raag Bageshri flute",
        "Chopin nocturne calm", "Erik Satie soothing piano", "Debussy clair de lune",
        "soothing acoustic guitar", "peaceful Sanskrit shanti mantra", "relaxing piano strings",
        "Nils Frahm soft piano", "Ronu Majumdar calm flute"
    )

    private val SEEDS_WEATHER_RAIN = listOf(
        "Raag Megh Malhar", "Miyan Ki Malhar", "Bollywood monsoon melody",
        "Odia barsha song", "Rabindra Sangeet barsha", "Ilaiyaraaja rain melody",
        "A R Rahman monsoon acoustic"
    )

    fun detectLiveWindow(context: Context): CircadianWindow {
        val cal = Calendar.getInstance()
        val mins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

        val isDnd = try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } catch (_: Throwable) {
            false
        }

        if (isDnd && (mins >= 20 * 60 + 30 || mins < 6 * 60)) {
            return CircadianWindow.SLEEP_SANCTUARY
        }

        return when {
            mins in (4 * 60 + 30) until (8 * 60) -> CircadianWindow.DAWN_WAKEUP
            mins in (8 * 60) until (12 * 60 + 30) -> CircadianWindow.MORNING_FOCUS
            mins in (12 * 60 + 30) until (16 * 60 + 30) -> CircadianWindow.AFTERNOON_CRUISE
            mins in (16 * 60 + 30) until (20 * 60 + 30) -> CircadianWindow.EVENING_SURGE
            mins in (20 * 60 + 30) until (22 * 60 + 30) -> CircadianWindow.TWILIGHT_UNPLUGGED
            else -> CircadianWindow.SLEEP_SANCTUARY
        }
    }

    fun getLiveWidgetSubtitle(context: Context): String {
        val window = detectLiveWindow(context)
        val loc = LocationStore.load(context)
        val weather = WeatherClient.getCachedOrRefresh(context, loc.lat, loc.lon)
        val wTag = when {
            weather.sky == SkyWeather.RAIN || weather.sky == SkyWeather.THUNDERSTORM -> "Rain"
            weather.tempC >= 36f -> "Warm"
            weather.tempC <= 16f -> "Cool"
            else -> "Clear"
        }
        val vibe = when (window) {
            CircadianWindow.DAWN_WAKEUP -> "Bhajan · Sanskrit · Raga"
            CircadianWindow.MORNING_FOCUS -> "Classical & Crisp Melodies"
            CircadianWindow.AFTERNOON_CRUISE -> "Bollywood · Odia · Regional"
            CircadianWindow.EVENING_SURGE -> if (wTag == "Rain") "Fusion & Monsoon" else "Energetic · Rock · Fusion"
            CircadianWindow.TWILIGHT_UNPLUGGED -> "Unplugged & Acoustic"
            CircadianWindow.SLEEP_SANCTUARY -> "Soothing · Sleep-Safe"
        }
        return "${window.label} · $wTag · $vibe"
    }

    fun buildRollPlan(context: Context, preset: MoodPreset): MoodRollPlan {
        val window = detectLiveWindow(context)
        val loc = LocationStore.load(context)
        val weather = WeatherClient.getCachedOrRefresh(context, loc.lat, loc.lon)
        val isRain = weather.sky == SkyWeather.RAIN || weather.sky == SkyWeather.THUNDERSTORM
        val isSunday = Calendar.getInstance().get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY
        val pulse = ListeningPulseStore.getWeeklySummary(context)
        val heavyClassicalWeek = pulse.trackCount >= 8 && pulse.classicalCount * 2 >= pulse.trackCount

        val weatherTag = when {
            weather.sky == SkyWeather.THUNDERSTORM -> "Storm"
            weather.sky == SkyWeather.RAIN -> "Rain"
            weather.tempC >= 36f -> "Hot"
            weather.tempC <= 16f -> "Cool"
            else -> "Clear"
        }

        val allowLong = when (preset) {
            MoodPreset.SACRED, MoodPreset.CLASSICAL, MoodPreset.SOOTHING -> true
            MoodPreset.AUTO_PILOT -> window.allowLongPieces
            else -> false
        }
        val allowRemixes = preset == MoodPreset.DJ_EDM ||
            (preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.EVENING_SURGE)

        val pool = ArrayList<String>()
        val isDndFocus = try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val f = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } catch (_: Throwable) {
            false
        }
        val audioRoute = SpotifyPrefsStore.getRecentAudioRouteContext(context)

        when (preset) {
            MoodPreset.AUTO_PILOT -> {
                if (isDndFocus) {
                    // Auto Study / Focus Mode synced with Samsung DND: pure calming, classical & soothing focus
                    pool.addAll(SEEDS_SOOTHING.shuffled(rng).take(5))
                    pool.addAll(SEEDS_CLASSICAL.shuffled(rng).take(5))
                } else if (audioRoute == "CAR" && window != CircadianWindow.SLEEP_SANCTUARY) {
                    // Android Auto / Car Drive: upbeat anthems, energetic & rhythmic road melodies
                    pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(5))
                    pool.addAll(SEEDS_HINDI.shuffled(rng).take(4))
                    pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(3))
                    pool.addAll(SEEDS_ODIA_EAST.shuffled(rng).take(2))
                } else {
                    when (window) {
                    CircadianWindow.DAWN_WAKEUP -> {
                        pool.addAll(SEEDS_SACRED)
                        pool.addAll(listOf("Raag Bhairav bansuri", "Odissi classical raga", "Ahir Bhairav sitar"))
                        if (isSunday) pool.addAll(SEEDS_CLASSICAL.take(4))
                    }
                    CircadianWindow.MORNING_FOCUS -> {
                        pool.addAll(SEEDS_CLASSICAL)
                        if (heavyClassicalWeek) {
                            pool.addAll(SEEDS_HINDI.shuffled(rng).take(4))
                            pool.addAll(SEEDS_ODIA_EAST.shuffled(rng).take(4))
                        } else {
                            pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(3))
                        }
                    }
                    CircadianWindow.AFTERNOON_CRUISE -> {
                        pool.addAll(SEEDS_HINDI.shuffled(rng).take(5))
                        pool.addAll(SEEDS_ODIA_EAST.shuffled(rng).take(5))
                        pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(3))
                    }
                    CircadianWindow.EVENING_SURGE -> {
                        pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(6))
                        pool.addAll(SEEDS_DJ_EDM.shuffled(rng).take(4))
                        pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(3))
                    }
                    CircadianWindow.TWILIGHT_UNPLUGGED -> {
                        pool.addAll(SEEDS_UNPLUGGED)
                        pool.addAll(SEEDS_SOOTHING.shuffled(rng).take(4))
                        pool.addAll(SEEDS_ODIA_EAST.shuffled(rng).take(3))
                    }
                    CircadianWindow.SLEEP_SANCTUARY -> {
                        pool.addAll(SEEDS_SOOTHING)
                    }
                    }
                    if (audioRoute == "BUDS" && window != CircadianWindow.SLEEP_SANCTUARY) {
                        // Galaxy Buds2 Pro: richer unplugged, acoustic & classical immersion
                        pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(3))
                        pool.addAll(SEEDS_CLASSICAL.shuffled(rng).take(2))
                    }
                }
                if (isRain && !isDndFocus && window != CircadianWindow.SLEEP_SANCTUARY) {
                    pool.addAll(SEEDS_WEATHER_RAIN.shuffled(rng).take(3))
                }
            }
            MoodPreset.ENERGETIC -> pool.addAll(SEEDS_ENERGETIC)
            MoodPreset.DJ_EDM -> pool.addAll(SEEDS_DJ_EDM)
            MoodPreset.UNPLUGGED -> pool.addAll(SEEDS_UNPLUGGED)
            MoodPreset.HINDI -> pool.addAll(SEEDS_HINDI)
            MoodPreset.ODIA_EAST -> pool.addAll(SEEDS_ODIA_EAST)
            MoodPreset.ENGLISH -> pool.addAll(SEEDS_ENGLISH)
            MoodPreset.SACRED -> pool.addAll(SEEDS_SACRED)
            MoodPreset.CLASSICAL -> {
                pool.addAll(SEEDS_CLASSICAL)
                if (window == CircadianWindow.DAWN_WAKEUP) pool.add("Raag Bhairav")
                if (window == CircadianWindow.EVENING_SURGE) pool.add("Raag Yaman")
                if (window == CircadianWindow.SLEEP_SANCTUARY) pool.add("Raag Darbari Kanada")
            }
            MoodPreset.SOOTHING -> pool.addAll(SEEDS_SOOTHING)
        }

        val pickedSeeds = pool.distinct().shuffled(rng).take(6)

        val popBandRoll = rng.nextInt(5)
        val (minPop, maxPop, popLabel) = when (popBandRoll) {
            0 -> Triple(10, 42, "Hidden Gems")
            1 -> Triple(20, 56, "Fresh Cuts")
            2 -> Triple(30, 68, "Cult Picks")
            3 -> Triple(15, 72, "Deep Mix")
            else -> Triple(12, 65, "Unheard Mix")
        }

        val pacingArc = when {
            preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.DAWN_WAKEUP -> PacingArc.SUNRISE_BUILD
            preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.TWILIGHT_UNPLUGGED -> PacingArc.SUNSET_WINDDOWN
            preset == MoodPreset.SOOTHING || (preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.SLEEP_SANCTUARY) -> PacingArc.STEADY_FLOW
            else -> PacingArc.values()[rng.nextInt(PacingArc.values().size)]
        }

        val specs = ArrayList<DiscoveryQuerySpec>(pickedSeeds.size)
        var headlineEra = "Multi-Era"
        for ((idx, seed) in pickedSeeds.withIndex()) {
            val useYearFilter = when (preset) {
                MoodPreset.SACRED, MoodPreset.CLASSICAL, MoodPreset.SOOTHING -> false
                else -> (idx % 2 == 0)
            }
            val era = when (preset) {
                MoodPreset.DJ_EDM, MoodPreset.UNPLUGGED -> DECADES_MODERN[rng.nextInt(DECADES_MODERN.size)]
                else -> DECADES_ALL[rng.nextInt(DECADES_ALL.size)]
            }
            if (idx == 0 && useYearFilter) headlineEra = era

            val fullQuery = if (useYearFilter) "$seed year:$era" else seed
            val maxOffset = when (preset) {
                MoodPreset.ODIA_EAST, MoodPreset.SACRED -> 25
                MoodPreset.CLASSICAL, MoodPreset.UNPLUGGED -> 35
                else -> 45
            }
            val offset = if (idx == 0) rng.nextInt(12) else 5 + rng.nextInt(maxOffset)
            specs.add(
                DiscoveryQuerySpec(
                    query = fullQuery,
                    offset = offset,
                    minPop = minPop,
                    maxPop = maxPop,
                    allowLongPieces = allowLong,
                    orbitLabel = seed,
                    eraLabel = if (useYearFilter) era else "All-Era"
                )
            )
        }

        val modeTitle = if (preset == MoodPreset.AUTO_PILOT) "${window.label} ($weatherTag)" else preset.shortLabel
        val dna = "$modeTitle · $popLabel · $headlineEra"
        return MoodRollPlan(
            preset = preset,
            window = window,
            weatherTag = weatherTag,
            pacingArc = pacingArc,
            queries = specs,
            dnaSummary = dna,
            allowLongPieces = allowLong,
            allowRemixes = allowRemixes
        )
    }

    private val HARD_JUNK_REGEX = Regex(
        """\b(karaoke|8d\s*audio|ringtone|tribute\s*to|made\s*famous\s*by)\b""",
        RegexOption.IGNORE_CASE
    )
    private val SLOWED_REMIX_REGEX = Regex(
        """\b(slowed|reverb|sped\s*up|lofi\s*flip)\b""",
        RegexOption.IGNORE_CASE
    )
    private val HOLIDAY_REGEX = Regex(
        """\b(christmas|xmas|jingle\s*bells|santa\s*claus|silent\s*night|feliz\s*navidad|mistletoe)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isCleanTrack(name: String, durationMs: Long, allowLongPieces: Boolean, allowRemixes: Boolean = false): Boolean {
        if (name.isBlank()) return false
        if (HARD_JUNK_REGEX.containsMatchIn(name)) return false
        if (!allowRemixes && SLOWED_REMIX_REGEX.containsMatchIn(name)) return false
        if (HOLIDAY_REGEX.containsMatchIn(name)) {
            val cal = Calendar.getInstance()
            val isChristmas = cal.get(Calendar.MONTH) == Calendar.DECEMBER &&
                cal.get(Calendar.DAY_OF_MONTH) in 24..25
            if (!isChristmas) return false
        }
        if (durationMs < 85_000L) return false
        val maxDur = if (allowLongPieces) 38L * 60_000L else 12L * 60_000L
        if (durationMs > maxDur) return false
        return true
    }
}
