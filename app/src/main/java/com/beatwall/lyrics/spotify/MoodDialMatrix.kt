package com.beatwall.lyrics.spotify

import android.app.NotificationManager
import android.content.Context
import com.beatwall.lyrics.ListeningPulseStore
import com.beatwall.lyrics.LocationStore
import com.beatwall.lyrics.SkyWeather
import com.beatwall.lyrics.WeatherClient
import java.security.SecureRandom
import java.util.Calendar
import java.util.Locale

enum class MoodPreset(val id: String, val label: String, val shortLabel: String) {
    AUTO_PILOT("auto_pilot", "Auto-Pilot (Now)", "Auto-Pilot"),
    ENERGETIC("energetic", "Energetic", "Energetic"),
    DJ_EDM("dj_edm", "DJ & EDM", "DJ & EDM"),
    UNPLUGGED("unplugged", "Unplugged", "Unplugged"),
    HINDI("hindi", "Hindi", "Hindi"),
    ODIA("odia", "Odia", "Odia"),
    SAMBALPURI("sambalpuri", "Sambalpuri", "Sambalpuri"),
    SOUTH_FOLK("south_folk", "South & Folk", "South & Folk"),
    ENGLISH("english", "English", "English"),
    GOLD_2000S("gold_2000s", "2000s Gold", "2000s Gold"),
    SACRED("sacred", "Sacred", "Sacred"),
    CLASSICAL("classical", "Classical", "Classical"),
    SOOTHING("soothing", "Soothing", "Soothing");

    companion object {
        fun fromId(id: String?): MoodPreset {
            if (id == "odia_east") return ODIA
            return values().firstOrNull { it.id == id } ?: AUTO_PILOT
        }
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
        // Modern soulful & cinematic voices (Odia, Hindi, Sanskrit & Telugu)
        "Agam Aggarwal stotram", "Nikhar Juneja bhajan", "Narci bhakti",
        "Shankar Mahadevan stotram", "Kailash Kher Shiva", "Braj Mohan Odia bhajan",
        "Jubin Nautiyal bhakti", "Hansraj Raghuwanshi Shiva", "Sachet Parampara bhakti",
        "Vishal Mishra bhakti", "Uma Mohan Sanskrit mantra", "Sounds of Isha Sanskrit",
        // Broad language & form discovery seeds (pulls hundreds of modern & timeless singers)
        "modern Sanskrit stotram", "new Hindi bhakti song", "Odia Jagannath bhajan",
        "Odia bhakti geeta", "Telugu devotional keerthanalu", "Telugu bhakti songs",
        "Shiva stotram mantra", "Ganesh stotram mantra", "Devi stotram Sanskrit",
        "Krishna bhajan soulful", "Hanuman bhajan modern", "Vishnu sahasranamam",
        "Bhikari Bal Odia bhajan", "Arabinda Muduli Odia bhajan", "Namita Agrawal Odia bhajan",
        "S P Balasubrahmanyam Telugu devotional", "Annamayya Keerthanalu Telugu", "M S Subbulakshmi stotram"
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
        // Peak 2000s-2010s Bollywood Golden Jewels
        "KK Bollywood hits 2000s", "Pritam Emraan Hashmi hits", "Mohit Chauhan Bollywood melody",
        "Atif Aslam Bollywood 2000s", "Mithoon Bollywood romantic", "Mustafa Zahid Bollywood",
        "Shaan Hindi romantic 2000s", "Sonu Nigam Bollywood 2000s", "Shreya Ghoshal Hindi melody",
        "Vishal Shekhar Bollywood hits", "Shankar Ehsaan Loy Hindi", "A R Rahman Hindi melody",
        "Roop Kumar Rathod Hindi", "Jatin Lalit 90s 2000s Hindi", "Himesh Reshammiya melodic",
        // Fresh Modern Hindi & Soulful Indie
        "Arijit Singh Hindi melody", "Vishal Mishra Hindi", "Sachet Parampara Hindi",
        "Amit Trivedi Bollywood", "Jubin Nautiyal Hindi", "Darshan Raval Hindi",
        "Aditya Rikhari Hindi indie", "Anuv Jain Hindi indie"
    )

    private val SEEDS_ODIA = listOf(
        // 2000s-2010s Odia Cinema & Album Golden Era (Chocolate era & icons)
        "Chocolate Odia movie songs", "Ira Mohanty Odia melody", "Tapu Mishra Odia romantic",
        "Bibhu Kishore Odia hits", "Kumar Bapi Odia album", "Goodly Rath Odia hits",
        "Prem Anand Odia romantic", "Abhijit Majumdar Odia", "Babul Supriyo Odia song",
        "T Souri Odia melody", "Odia 2000s romantic album", "Odia 2010s movie hits",
        // Humane Sagar Era & Modern Odia Wave
        "Humane Sagar Odia romantic", "Humane Sagar Odia hits", "Swayam Padhi Odia",
        "Kuldeep Pattanaik Odia", "Diptirekha Padhi Odia", "Ananya Sritam Nanda Odia",
        "Satyajeet Pradhan Odia", "Gaurav Anand Odia", "Odia modern romantic hits",
        // Timeless Odia Classics
        "Akshaya Mohanty Odia", "Prafulla Kar Odia", "Sikandar Alam Odia"
    )

    private val SEEDS_SAMBALPURI = listOf(
        "Sefali Sambalpuri song", "Rangabati Sambalpuri", "Mantu Chhuria Sambalpuri",
        "Umakanta Barik Sambalpuri", "Aseema Panda Sambalpuri", "Shantanu Sahu Sambalpuri",
        "Dalkhai Sambalpuri folk", "Rasar Keli Sambalpuri", "Jitendra Haripal Sambalpuri",
        "Krishna Patel Sambalpuri", "Archana Padhi Sambalpuri", "Sambalpuri hit dance song",
        "modern Sambalpuri folk pop", "Sambalpuri romantic melody", "Western Odisha folk hit"
    )

    private val SEEDS_SOUTH_FOLK = listOf(
        // High-Energy Telugu Folk & Mass Folk
        "Mangli Telugu folk song", "Ram Miriyala Telugu folk", "Penchal Das Telugu folk",
        "Folk Studio Telugu energetic", "Telangana folk mass song", "Rahul Sipligunj Telugu",
        // High-Energy Telugu & Tamil Cinema
        "Anirudh Ravichander energetic Tamil", "Devi Sri Prasad Telugu mass", "Thaman S Telugu hits",
        "M M Keeravani Telugu", "Mani Sharma Telugu energetic", "Harris Jayaraj Tamil hits",
        "Yuvan Shankar Raja Tamil", "A R Rahman Tamil Telugu", "Ilaiyaraaja Tamil melody",
        "Sid Sriram Telugu Tamil", "Santhosh Narayanan Tamil",
        // Bengali East Flavor
        "Anupam Roy Bengali", "Fossils Rupam Islam Bengali"
    )

    private val SEEDS_ENGLISH = listOf(
        // Kota-Era 2000s-2010s Iconic Pop & Rock Nostalgia
        "Lenka Everything at Once", "Britney Spears Criminal Toxic", "Green Day Boulevard of Broken Dreams",
        "Madonna pop hits", "Avril Lavigne 2000s rock pop", "Katy Perry 2010s pop hits",
        "Rihanna pop anthem", "Bruno Mars upbeat pop", "Maroon 5 2000s pop rock",
        "Shakira energetic pop", "Enrique Iglesias 2000s hits", "Linkin Park rock anthem",
        "Coldplay melodic rock", "OneRepublic pop rock", "Adele pop vocal", "Owl City Fireflies",
        // High-Energy Modern Global English (2018-2026)
        "The Weeknd energetic synth", "Dua Lipa upbeat dance pop", "Imagine Dragons energetic",
        "Post Malone modern pop", "Billie Eilish modern pop", "Glass Animals Heat Waves",
        "Benson Boone modern rock pop", "Sia motivational pop", "Alan Walker energetic", "Fall Out Boy energetic"
    )

    private val SEEDS_GOLD_2000S = listOf(
        "2000s Bollywood hits KK Pritam", "2010s Bollywood romantic hits", "Emraan Hashmi hit songs",
        "Atif Aslam Mohit Chauhan 2000s", "Lenka Britney Spears 2000s pop", "Green Day Linkin Park 2000s",
        "2000s English pop nostalgia hits", "2010s English pop anthems", "Chocolate Odia movie songs",
        "2000s Odia album hits Ira Mohanty", "Tapu Mishra Bibhu Kishore Odia", "Humane Sagar Odia golden hits",
        "Sefali Sambalpuri classic hit", "Shaan Sonu Nigam 2000s Bollywood"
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
                    // Android Auto / Car Drive: upbeat anthems, South mass hits, Sambalpuri & 2000s road classics
                    pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(4))
                    pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(3))
                    pool.addAll(SEEDS_SAMBALPURI.shuffled(rng).take(2))
                    pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(3))
                    pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(2))
                } else {
                    when (window) {
                        CircadianWindow.DAWN_WAKEUP -> {
                            pool.addAll(SEEDS_SACRED)
                            pool.addAll(listOf("Raag Bhairav bansuri", "Odissi classical raga", "Ahir Bhairav sitar"))
                            if (isSunday) pool.addAll(SEEDS_CLASSICAL.take(4))
                        }
                        CircadianWindow.MORNING_FOCUS -> {
                            pool.addAll(SEEDS_CLASSICAL.shuffled(rng).take(5))
                            if (heavyClassicalWeek) {
                                pool.addAll(SEEDS_ODIA.shuffled(rng).take(3))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(3))
                            } else {
                                pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(3))
                                pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(3))
                            }
                        }
                        CircadianWindow.AFTERNOON_CRUISE -> {
                            pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                            pool.addAll(SEEDS_ODIA.shuffled(rng).take(4))
                            pool.addAll(SEEDS_HINDI.shuffled(rng).take(3))
                            pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(2))
                        }
                        CircadianWindow.EVENING_SURGE -> {
                            pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(4))
                            pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(3))
                            pool.addAll(SEEDS_SAMBALPURI.shuffled(rng).take(3))
                            pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(3))
                            pool.addAll(SEEDS_DJ_EDM.shuffled(rng).take(2))
                        }
                        CircadianWindow.TWILIGHT_UNPLUGGED -> {
                            pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(5))
                            pool.addAll(SEEDS_ODIA.shuffled(rng).take(3))
                            pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(3))
                            pool.addAll(SEEDS_SOOTHING.shuffled(rng).take(3))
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
            MoodPreset.ODIA -> pool.addAll(SEEDS_ODIA)
            MoodPreset.SAMBALPURI -> pool.addAll(SEEDS_SAMBALPURI)
            MoodPreset.SOUTH_FOLK -> pool.addAll(SEEDS_SOUTH_FOLK)
            MoodPreset.ENGLISH -> pool.addAll(SEEDS_ENGLISH)
            MoodPreset.GOLD_2000S -> pool.addAll(SEEDS_GOLD_2000S)
            MoodPreset.SACRED -> pool.addAll(SEEDS_SACRED)
            MoodPreset.CLASSICAL -> {
                pool.addAll(SEEDS_CLASSICAL)
                if (window == CircadianWindow.DAWN_WAKEUP) pool.add("Raag Bhairav")
                if (window == CircadianWindow.EVENING_SURGE) pool.add("Raag Yaman")
                if (window == CircadianWindow.SLEEP_SANCTUARY) pool.add("Raag Darbari Kanada")
            }
            MoodPreset.SOOTHING -> pool.addAll(SEEDS_SOOTHING)
        }

        // BeatWall v26.0 — Organic Graph-Hopping: weave up to 2 learned Taste-DNA artists for this mood
        val learnedArtists = SpotifyPrefsStore.getTopArtistsForMood(context, preset.id, 3)
        val pickedSeeds = ArrayList<String>(6)
        val baseShuffled = pool.distinct().shuffled(rng)
        if (learnedArtists.isNotEmpty() && preset != MoodPreset.AUTO_PILOT) {
            val hops = learnedArtists.shuffled(rng).take(2)
            for (artist in hops) {
                if (pickedSeeds.size < 2) pickedSeeds.add(artist)
            }
        }
        for (seed in baseShuffled) {
            if (pickedSeeds.size >= 6) break
            if (seed !in pickedSeeds) pickedSeeds.add(seed)
        }

        val pacingArc = when {
            preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.DAWN_WAKEUP -> PacingArc.SUNRISE_BUILD
            preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.TWILIGHT_UNPLUGGED -> PacingArc.SUNSET_WINDDOWN
            preset == MoodPreset.SOOTHING || (preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.SLEEP_SANCTUARY) -> PacingArc.STEADY_FLOW
            else -> PacingArc.values()[rng.nextInt(PacingArc.values().size)]
        }

        // BeatWall v26.0 — 3-Tier Mixed-Bag Query Splitting (Jewels + Fresh Modern + Unexplored Gems)
        val popLabel = "Mixed Bag"
        val specs = ArrayList<DiscoveryQuerySpec>(pickedSeeds.size)
        var headlineEra = if (preset == MoodPreset.GOLD_2000S) "2000-2016" else "Multi-Era"
        val maxDeepOffset = when (preset) {
            MoodPreset.SACRED, MoodPreset.SAMBALPURI -> 8
            MoodPreset.ODIA, MoodPreset.SOUTH_FOLK, MoodPreset.CLASSICAL, MoodPreset.UNPLUGGED -> 12
            else -> 16
        }
        for ((idx, seed) in pickedSeeds.withIndex()) {
            val tier = idx % 3 // 0 = Iconic Jewels, 1 = Fresh Modern, 2 = Unexplored Gems
            val (qMinPop, qMaxPop, offset, useYearFilter, era) = when (tier) {
                0 -> {
                    val useYr = preset == MoodPreset.GOLD_2000S
                    Quad(42, 100, rng.nextInt(4), useYr, if (useYr) "2000-2016" else "All-Era")
                }
                1 -> {
                    val useYr = preset !in setOf(MoodPreset.SACRED, MoodPreset.CLASSICAL, MoodPreset.SOOTHING, MoodPreset.GOLD_2000S, MoodPreset.SAMBALPURI)
                    val yr = if (preset == MoodPreset.GOLD_2000S) "2005-2015" else "2021-2026"
                    Quad(24, 92, rng.nextInt(6), useYr, if (useYr) yr else "All-Era")
                }
                else -> {
                    val useYr = preset !in setOf(MoodPreset.SACRED, MoodPreset.CLASSICAL, MoodPreset.SOOTHING, MoodPreset.SAMBALPURI) && rng.nextBoolean()
                    val yr = if (preset == MoodPreset.GOLD_2000S) "2000-2014" else DECADES_ALL[rng.nextInt(DECADES_ALL.size)]
                    val deepOff = 3 + rng.nextInt(maxOf(4, maxDeepOffset - 2))
                    Quad(8, 62, deepOff, useYr, if (useYr) yr else "All-Era")
                }
            }
            val fullQuery = if (useYearFilter && !seed.contains("year:")) "$seed year:$era" else seed
            specs.add(
                DiscoveryQuerySpec(
                    query = fullQuery,
                    offset = offset,
                    minPop = qMinPop,
                    maxPop = qMaxPop,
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

    private val SACRED_EXCLUDED_REGEX = Regex(
        """\b(shabad|gurbani|gurudwara|waheguru|satnam|khalsa|hazuri\s*ragi|ragi|bhai\s+\w+\s+singh|japji|rehras|sukhmani|gospel|hymn|jesus|christ|church|worship|hillsong|hallelujah|praise\s+the\s+lord|christmas|carol|nasheed|naat|qawwali|hamd|allah|ramadan|eid|sufi|ghazal|dj\s+remix|club\s+mix|party\s+mix)\b""",
        RegexOption.IGNORE_CASE
    )

    /** Exclusion-based Sacred filter: allows any Odia, Hindi, Sanskrit, or Telugu devotional artist/deity while filtering out off-genre or non-matching traditions. */
    fun isSacredTrackAllowed(trackName: String, artistName: String, albumName: String): Boolean {
        val hay = "$trackName $artistName $albumName"
        return !SACRED_EXCLUDED_REGEX.containsMatchIn(hay)
    }

    /** Smart query expansion for the widget's 🔍 Quick Mood Search button. */
    fun expandCustomSearchQueries(rawQuery: String): List<String> {
        val q = rawQuery.trim()
        val low = q.lowercase(Locale.US)
        return when {
            low == "ganesh" || low == "ganesha" || low == "ganpati" -> listOf(
                "Ganesh stotram mantra", "Agam Aggarwal Ganesh", "Shankar Mahadevan Ganesh",
                "Ganpati bhajan modern", "Ganesh Atharvashirsha"
            )
            low == "shiv" || low == "shiva" || low == "mahadev" -> listOf(
                "Agam Aggarwal Shiva", "Kailash Kher Shiva", "Nikhar Juneja Shiva",
                "Shiv Tandav Stotram", "Hansraj Raghuwanshi Shiva", "Narci Shiva"
            )
            low == "jagannath" || low == "odia bhajan" || low == "tarini" -> listOf(
                "Braj Mohan Odia Jagannath bhajan", "Odia Jagannath bhajan",
                "Bhikari Bal Odia bhajan", "Namita Agrawal Odia bhajan", "Odia bhakti geeta"
            )
            low == "hanuman" || low == "ram" || low == "krishna" || low == "devi" || low == "durga" -> listOf(
                "Agam Aggarwal $q", "Nikhar Juneja $q", "Narci $q",
                "$q stotram mantra", "$q bhajan modern"
            )
            low == "love" || low == "romantic" -> listOf(
                "Hindi romantic melody", "Odia romantic song", "Arijit Singh romantic",
                "Shreya Ghoshal love song", "modern Bollywood romantic"
            )
            low == "energy" || low == "energetic" || low == "gym" || low == "workout" -> listOf(
                "energetic motivational rock", "Hindi high energy anthem", "Narci energetic",
                "Anirudh Ravichander energetic", "workout upbeat rock pop"
            )
            low == "odia" -> listOf(
                "Odia modern melody", "Human Sagar Odia", "Odia romantic evergreen",
                "Akshaya Mohanty Odia", "Swayam Padhi Odia"
            )
            low == "telugu" -> listOf(
                "Telugu melody hit", "Sid Sriram Telugu", "Devi Sri Prasad Telugu",
                "M M Keeravani Telugu", "Thaman Telugu melody"
            )
            low == "english" -> listOf(
                "English melodic rock pop", "Coldplay Imagine Dragons", "OneRepublic pop rock",
                "Ed Sheeran acoustic pop", "English motivational anthem"
            )
            else -> listOf(q, "$q melody", "$q hits", "$q acoustic")
        }
    }

    private data class Quad<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)

    /** BeatWall v26.0 — Strict genre-purity gate for blending Liked Songs into mood queues. */
    fun doesTrackMatchMood(preset: MoodPreset, trackName: String, artistName: String, albumName: String): Boolean {
        val hay = "$trackName $artistName $albumName".lowercase(Locale.US)
        return when (preset) {
            MoodPreset.AUTO_PILOT -> true
            MoodPreset.SACRED -> isSacredTrackAllowed(trackName, artistName, albumName) &&
                Regex("""\b(bhajan|mantra|stotram|aarti|chalisa|stuti|kirtan|shiv|shiva|mahadev|ganesh|ganpati|jagannath|krishna|ram|hanuman|durga|devi|narayan|vishnu|govinda|tarini|agam\s*aggarwal|nikhar\s*juneja|narci|kailash\s*kher|shankar\s*mahadevan|braj\s*mohan|bhikari\s*bal)\b""").containsMatchIn(hay)
            MoodPreset.CLASSICAL -> Regex("""\b(raag|raga|sitar|bansuri|santoor|sarod|tabla|veena|carnatic|hindustani|odissi|flute|classical|chaurasia|shankar|zakir|shivkumar|bhimsen|ms\s*subbulakshmi)\b""").containsMatchIn(hay)
            MoodPreset.SAMBALPURI -> Regex("""\b(sambalpuri|rangabati|dalkhai|rasarkeli|mantu\s*chhuria|jitendra\s*haripal|umakanta|rukshana|shantanu\s*sahu|kalahandia|western\s*odisha)\b""").containsMatchIn(hay)
            MoodPreset.ODIA -> Regex("""\b(odia|oriya|human\s*sagar|humane\s*sagar|akshaya\s*mohanty|aseema\s*panda|kuldeep\s*pattnaik|swayam\s*padhi|ira\s*mohanty|diptirekha|ananya\s*sritam|sefali|chocolate|abhijit\s*majumdar|prem\s*anand|goodly\s*rath)\b""").containsMatchIn(hay)
            MoodPreset.SOUTH_FOLK -> Regex("""\b(telugu|tamil|anirudh|devi\s*sri\s*prasad|thaman|keeravani|sid\s*sriram|mangli|folk|marfa|mass|pushpa|rrr|baahubali|vikram|leo|jailer|ala\s*vaikunthapurramuloo)\b""").containsMatchIn(hay)
            MoodPreset.ENGLISH -> Regex("""\b(lenka|britney|madonna|green\s*day|coldplay|imagine\s*dragons|onerepublic|linkin\s*park|ed\s*sheeran|the\s*weeknd|dua\s*lipa|billie\s*eilish|taylor\s*swift|maroon\s*5|bruno\s*mars|avicii|alan\s*walker)\b""").containsMatchIn(hay)
            MoodPreset.GOLD_2000S -> Regex("""\b(kk|sonu\s*nigam|shaan|atif\s*aslam|pritam|emraan|mohit\s*chauhan|shreya\s*ghoshal|sunidhi|vishal\s*shekhar|shankar\s*ehsaan\s*loy|himesh|rahat|roop\s*kumar|human\s*sagar|chocolate|lenka|green\s*day|britney)\b""").containsMatchIn(hay)
            MoodPreset.HINDI -> Regex("""\b(arijit|shreya|sonu\s*nigam|kk|pritam|rahman|amit\s*trivedi|vishal\s*mishra|jubin|darshan\s*raval|atif|mohit\s*chauhan|bollywood|hindi)\b""").containsMatchIn(hay)
            MoodPreset.UNPLUGGED -> Regex("""\b(unplugged|acoustic|coke\s*studio|mtv|live\s*session|reprise|stripped|piano\s*version)\b""").containsMatchIn(hay)
            MoodPreset.DJ_EDM -> Regex("""\b(remix|edm|dj|club|mashup|house|trance|bass|drop|avicii|martin\s*garrix|david\s*guetta|calvin\s*harris|marshmello|nucleya|kshmr)\b""").containsMatchIn(hay)
            MoodPreset.SOOTHING -> Regex("""\b(lofi|ambient|sleep|calm|rain|piano|flute|instrumental|peaceful|meditation|relax|soothing|acoustic)\b""").containsMatchIn(hay)
            MoodPreset.ENERGETIC -> Regex("""\b(rock|anthem|workout|power|energy|narci|anirudh|imagine\s*dragons|linkin\s*park|green\s*day|eminem|skillet|mass|tandav|energetic)\b""").containsMatchIn(hay)
        }
    }
}
