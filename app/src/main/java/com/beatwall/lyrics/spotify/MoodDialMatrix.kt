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
    AUTO_PILOT("auto_pilot", "Auto-Pilot (Now)", "Auto Now"),
    SACRED_STILL("sacred", "Sacred & Still", "Sacred"),
    STRINGS_SYMPHONIES("classical", "Strings & Symphonies", "Classical"),
    ROOTS_SOIL("roots", "Roots & Soil", "Roots"),
    VELVET_MEHFIL("mehfil", "Velvet & Mehfil", "Mehfil"),
    TIME_MACHINE("timemachine", "Time Machine", "Vintage"),
    PULSE_SPARK("pulse", "Pulse & Spark", "Pulse"),
    BLIND_EXPLORER("explorer", "Blind Explorer", "Explorer");

    companion object {
        fun fromId(id: String?): MoodPreset = values().firstOrNull { it.id == id } ?: AUTO_PILOT
    }
}

enum class CircadianWindow(val label: String, val allowLongPieces: Boolean) {
    DAWN_WAKEUP("Dawn", true),
    MORNING_FOCUS("Morning", true),
    AFTERNOON_CRUISE("Afternoon", false),
    EVENING_SURGE("Evening", false),
    TWILIGHT_MEHFIL("Twilight", false),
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
    val allowLongPieces: Boolean
)

/**
 * BeatWall v21.6 — 9-Axis Circadian & Weather Anti-Bubble Discovery Matrix
 *
 * Combines:
 * 1. Cultural/Language Orbit   2. Decade Window (`year:`)   3. Popularity Sweet-Spot
 * 4. Musical Texture           5. Discovery Entry Mode      6. Solar/Prahar Gravity
 * 7. Vocal/Instrumental Ratio  8. Pacing Arc                9. Hard Anti-Repetition & Junk Shield
 */
object MoodDialMatrix {

    private val rng = SecureRandom()

    private val DECADES_ALL = listOf(
        "1960-1974", "1975-1986", "1987-1995", "1996-2003",
        "2004-2011", "2012-2017", "2018-2022", "2023-2026"
    )
    private val DECADES_VINTAGE = listOf("1958-1972", "1973-1984", "1985-1994", "1995-2004")
    private val DECADES_MODERN = listOf("2010-2016", "2017-2021", "2022-2026")

    // Curated composer/maestro/texture seeds across all 10 cultural orbits
    private val SEEDS_DAWN_SACRED = listOf(
        "Sanskrit stotram", "Vedic chant peace", "Raag Bhairav bansuri",
        "Ahir Bhairav sitar", "Uma Mohan Sanskrit", "Pt Jasraj morning",
        "Bhikari Bal Odia bhajan", "Arabinda Muduli bhajan", "M S Subbulakshmi suprabhatam",
        "Hariprasad Chaurasia morning flute", "Rabindra Sangeet morning", "Debussy solo piano calm"
    )

    private val SEEDS_MORNING_FOCUS = listOf(
        "Vivaldi concerto strings", "Bach cello solo", "Chopin etude piano",
        "Shivkumar Sharma santoor", "Amjad Ali Khan sarod", "Carnatic violin instrumental",
        "Anoushka Shankar sitar", "Amit Trivedi acoustic", "Odia melody Akshaya Mohanty",
        "Prafulla Kar Odia", "Ludovico Einaudi piano", "Max Richter strings"
    )

    private val SEEDS_AFTERNOON_CRUISE = listOf(
        "Raag Bhimpalasi", "Raag Multani instrumental", "Salil Chowdhury melody",
        "Madan Mohan classic", "Ilaiyaraaja melody", "M M Keeravani Telugu melody",
        "Vidyasagar Tamil melody", "Coke Studio acoustic", "Anupam Roy Bengali",
        "Shantanu Moitra Hindi", "Sikandar Alam Odia", "Nikhil Banerjee sitar"
    )

    private val SEEDS_EVENING_ENERGETIC = listOf(
        "Agam Carnatic rock", "Thaikkudam Bridge", "Indian Ocean band",
        "Raghu Dixit folk", "Advaita Indian fusion", "When Chai Met Toast",
        "The Local Train", "Coke Studio Bharat", "Raag Yaman jugalbandi",
        "Raag Hamsadhwani", "A R Rahman Tamil energetic", "Devi Sri Prasad Telugu upbeat",
        "Pritam acoustic rock", "Odia indie modern upbeat", "Bengali folk rock"
    )

    private val SEEDS_TWILIGHT_MEHFIL = listOf(
        "Jagjit Singh ghazal", "Mehdi Hassan ghazal", "Begum Akhtar ghazal",
        "Nusrat Fateh Ali Khan qawwali", "Abida Parveen sufi", "MTV Unplugged Hindi",
        "Kaushiki Chakraborty thumri", "Raag Bageshri", "Raag Yaman Kalyan",
        "Papon acoustic", "Shreya Ghoshal unplugged", "Bengali adhunik night",
        "Odia romantic classic", "Yo Yo Ma cello solo"
    )

    private val SEEDS_SLEEP_SANCTUARY = listOf(
        "Raag Darbari Kanada alap", "Raag Malkauns flute", "Chopin nocturne piano",
        "Erik Satie gymnopedie", "Claude Debussy clair de lune", "tanpura meditation ambient",
        "Sanskrit shanti mantra calm", "solo harp sleep classical", "bansuri night alap",
        "Max Richter sleep", "Nils Frahm soft piano", "Ronu Majumdar night flute"
    )

    private val SEEDS_WEATHER_RAIN = listOf(
        "Raag Megh Malhar", "Miyan Ki Malhar", "Raag Desh monsoon",
        "monsoon ghazal rain", "Rabindra Sangeet barsha", "Odia barsha song",
        "Ilaiyaraaja rain melody", "A R Rahman rain acoustic"
    )

    private val SEEDS_ROOTS_REGIONAL = listOf(
        "Akshaya Mohanty Odia", "Prafulla Kar Odia", "Sikandar Alam Odia",
        "Odia indie melody", "Rabindra Sangeet classic", "Chandrabindoo Bengali",
        "Anupam Roy Bengali", "Ilaiyaraaja Tamil classic", "A R Rahman Tamil deep",
        "M M Keeravani Telugu", "Veturi Telugu melody", "Carnatic vocal kriti"
    )

    private val SEEDS_CLASSICAL_EAST_WEST = listOf(
        "Hariprasad Chaurasia bansuri", "Nikhil Banerjee sitar", "Vilayat Khan sitar",
        "Shivkumar Sharma santoor", "Bismillah Khan shehnai", "L Subramaniam violin",
        "M S Subbulakshmi Carnatic", "Bach violin concerto", "Vivaldi four seasons",
        "Tchaikovsky cello", "Rachmaninoff piano", "Debussy nocturne", "Beethoven sonata"
    )

    private val SEEDS_BLIND_EXPLORER = listOf(
        "Japanese city pop 1980", "Persian santoor traditional", "Spanish classical guitar",
        "Celtic acoustic folk", "Nordic neoclassical piano", "Pakistani indie acoustic",
        "Bossa nova acoustic guitar", "Turkish oud instrumental", "Carnatic mandolin U Srinivas",
        "Bengali baul folk", "Assamese folk acoustic", "Afro jazz instrumental",
        "French chanson acoustic", "Irish fiddle traditional", "Ambient cello solo"
    )

    fun detectLiveWindow(context: Context): CircadianWindow {
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val mins = hour * 60 + minute

        val isDnd = try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } catch (_: Throwable) {
            false
        }

        // Sleep-safe DND override after 8:30 PM or before 6:00 AM
        if (isDnd && (mins >= 20 * 60 + 30 || mins < 6 * 60)) {
            return CircadianWindow.SLEEP_SANCTUARY
        }

        return when {
            mins in (4 * 60 + 30) until (8 * 60) -> CircadianWindow.DAWN_WAKEUP
            mins in (8 * 60) until (12 * 60 + 30) -> CircadianWindow.MORNING_FOCUS
            mins in (12 * 60 + 30) until (16 * 60 + 30) -> CircadianWindow.AFTERNOON_CRUISE
            mins in (16 * 60 + 30) until (20 * 60 + 30) -> CircadianWindow.EVENING_SURGE
            mins in (20 * 60 + 30) until (22 * 60 + 30) -> CircadianWindow.TWILIGHT_MEHFIL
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
            CircadianWindow.DAWN_WAKEUP -> "Raga & Sanskrit"
            CircadianWindow.MORNING_FOCUS -> "Classical & Crisp Indie"
            CircadianWindow.AFTERNOON_CRUISE -> "Mid-Tempo Deep Cuts"
            CircadianWindow.EVENING_SURGE -> if (wTag == "Rain") "Fusion & Malhar" else "Energetic Fusion"
            CircadianWindow.TWILIGHT_MEHFIL -> "Ghazal & Unplugged"
            CircadianWindow.SLEEP_SANCTUARY -> "Sleep-Safe Nocturnes"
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
            MoodPreset.SACRED_STILL, MoodPreset.STRINGS_SYMPHONIES -> true
            MoodPreset.AUTO_PILOT -> window.allowLongPieces
            else -> false
        }

        // Base seed pool according to preset + biological circadian guardrails
        val pool = ArrayList<String>()
        when (preset) {
            MoodPreset.AUTO_PILOT -> {
                when (window) {
                    CircadianWindow.DAWN_WAKEUP -> {
                        pool.addAll(SEEDS_DAWN_SACRED)
                        if (isSunday) pool.addAll(SEEDS_CLASSICAL_EAST_WEST.take(4))
                    }
                    CircadianWindow.MORNING_FOCUS -> {
                        pool.addAll(SEEDS_MORNING_FOCUS)
                        if (heavyClassicalWeek) pool.addAll(SEEDS_ROOTS_REGIONAL.take(5))
                    }
                    CircadianWindow.AFTERNOON_CRUISE -> {
                        pool.addAll(SEEDS_AFTERNOON_CRUISE)
                        pool.addAll(SEEDS_ROOTS_REGIONAL.shuffled(rng).take(4))
                    }
                    CircadianWindow.EVENING_SURGE -> {
                        pool.addAll(SEEDS_EVENING_ENERGETIC)
                    }
                    CircadianWindow.TWILIGHT_MEHFIL -> {
                        pool.addAll(SEEDS_TWILIGHT_MEHFIL)
                    }
                    CircadianWindow.SLEEP_SANCTUARY -> {
                        pool.addAll(SEEDS_SLEEP_SANCTUARY)
                    }
                }
                if (isRain && window != CircadianWindow.SLEEP_SANCTUARY) {
                    pool.addAll(SEEDS_WEATHER_RAIN.shuffled(rng).take(3))
                }
            }
            MoodPreset.SACRED_STILL -> pool.addAll(SEEDS_DAWN_SACRED)
            MoodPreset.STRINGS_SYMPHONIES -> {
                pool.addAll(SEEDS_CLASSICAL_EAST_WEST)
                if (window == CircadianWindow.DAWN_WAKEUP) pool.add("Raag Bhairav")
                if (window == CircadianWindow.EVENING_SURGE) pool.add("Raag Yaman")
                if (window == CircadianWindow.SLEEP_SANCTUARY) pool.add("Raag Darbari Kanada")
            }
            MoodPreset.ROOTS_SOIL -> pool.addAll(SEEDS_ROOTS_REGIONAL)
            MoodPreset.VELVET_MEHFIL -> pool.addAll(SEEDS_TWILIGHT_MEHFIL)
            MoodPreset.TIME_MACHINE -> {
                pool.addAll(SEEDS_AFTERNOON_CRUISE)
                pool.addAll(SEEDS_ROOTS_REGIONAL)
                pool.addAll(SEEDS_TWILIGHT_MEHFIL.take(6))
            }
            MoodPreset.PULSE_SPARK -> pool.addAll(SEEDS_EVENING_ENERGETIC)
            MoodPreset.BLIND_EXPLORER -> pool.addAll(SEEDS_BLIND_EXPLORER)
        }

        val pickedSeeds = pool.distinct().shuffled(rng).take(6)

        // Axis 3: Anti-Cliché Popularity Tier (strictly avoids 76..100 viral loop)
        val popBandRoll = rng.nextInt(5)
        val (minPop, maxPop, popLabel) = when (popBandRoll) {
            0 -> Triple(8, 38, "Underground")
            1 -> Triple(18, 52, "Hidden Gems")
            2 -> Triple(30, 65, "Cult Cuts")
            3 -> Triple(15, 68, "Deep Mix")
            else -> Triple(10, 62, "Fresh Cuts")
        }

        // Axis 8: Pacing Arc
        val pacingArc = when {
            preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.DAWN_WAKEUP -> PacingArc.SUNRISE_BUILD
            preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.TWILIGHT_MEHFIL -> PacingArc.SUNSET_WINDDOWN
            preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.SLEEP_SANCTUARY -> PacingArc.STEADY_FLOW
            else -> PacingArc.values()[rng.nextInt(PacingArc.values().size)]
        }

        val specs = ArrayList<DiscoveryQuerySpec>(pickedSeeds.size)
        var headlineEra = "Multi-Era"
        for ((idx, seed) in pickedSeeds.withIndex()) {
            // Axis 2 + Axis 5: Roll era filter & deep-offset mining on alternating queries
            val useYearFilter = when (preset) {
                MoodPreset.TIME_MACHINE -> true
                MoodPreset.SACRED_STILL, MoodPreset.STRINGS_SYMPHONIES -> false
                else -> (idx % 2 == 0)
            }
            val era = when {
                preset == MoodPreset.TIME_MACHINE -> DECADES_VINTAGE[rng.nextInt(DECADES_VINTAGE.size)]
                preset == MoodPreset.PULSE_SPARK -> DECADES_MODERN[rng.nextInt(DECADES_MODERN.size)]
                else -> DECADES_ALL[rng.nextInt(DECADES_ALL.size)]
            }
            if (idx == 0 && useYearFilter) headlineEra = era

            val fullQuery = if (useYearFilter) "$seed year:$era" else seed
            // Deep-offset mining: jump past top-10 viral hits while staying safely inside catalog depth
            val maxOffset = when (preset) {
                MoodPreset.ROOTS_SOIL, MoodPreset.SACRED_STILL -> 45
                MoodPreset.BLIND_EXPLORER -> 90
                else -> 140
            }
            val offset = if (idx == 0) rng.nextInt(20) else 10 + rng.nextInt(maxOffset)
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
            allowLongPieces = allowLong
        )
    }

    private val JUNK_TITLE_REGEX = Regex(
        """\b(karaoke|8d\s*audio|slowed|reverb|sped\s*up|lofi\s*flip|ringtone|tribute\s*to|made\s*famous\s*by)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isCleanTrack(name: String, durationMs: Long, allowLongPieces: Boolean): Boolean {
        if (name.isBlank()) return false
        if (JUNK_TITLE_REGEX.containsMatchIn(name)) return false
        if (durationMs < 85_000L) return false
        val maxDur = if (allowLongPieces) 38L * 60_000L else 11L * 60_000L
        if (durationMs > maxDur) return false
        return true
    }
}
