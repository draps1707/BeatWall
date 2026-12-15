package com.beatwall.lyrics.spotify

import android.app.NotificationManager
import android.content.Context
import com.beatwall.lyrics.ListeningPulseStore
import com.beatwall.lyrics.LocationStore
import com.beatwall.lyrics.SkyWeather
import com.beatwall.lyrics.AuraPreferences
import com.beatwall.lyrics.WeatherClient
import com.beatwall.lyrics.WorldBiome
import java.security.SecureRandom
import java.util.Calendar
import java.util.Locale

enum class MoodPreset(val id: String, val label: String, val shortLabel: String) {
    AUTO_PILOT("auto_pilot", "Auto-Pilot 2.0", "Auto-Pilot"),
    ENERGETIC("energetic", "Adrenaline Power Mix", "Power Mix"),
    DJ_EDM("dj_edm", "DJ & Bass", "DJ & Bass"),
    UNPLUGGED("unplugged", "Unplugged & Acoustic", "Unplugged"),
    HINDI("hindi", "Hindi Soul & Hits", "Hindi Soul"),
    ODIA("odia", "Odia Albums & Classics", "Odia Albums"),
    SAMBALPURI("sambalpuri", "Sambalpuri", "Sambalpuri"),
    SOUTH_FOLK("south_folk", "South Cinema", "South Cinema"),
    ENGLISH("english", "English Pop & Rock", "English Pop"),
    GOLD_2000S("gold_2000s", "2000s–2010s Gold", "2000s Gold"),
    SACRED("sacred", "Prabhati & Temple Bhakti", "Temple Bhakti"),
    SHAKTI_TANDAV("shakti_tandav", "Shakti & Tandav", "Shakti Tandav"),
    CLASSICAL("classical", "Raga & Classical", "Classical"),
    SOOTHING("soothing", "Night Calm & Sleep", "Night Calm"),
    MONSOON_DRIVE("monsoon_drive", "Monsoon & Long Drive", "Long Drive");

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
    @Volatile private var autoPilotBlendCursor = 0

    private val DECADES_ALL = listOf(
        "1970-1982", "1983-1993", "1994-2002", "2003-2010",
        "2011-2016", "2017-2021", "2022-2026"
    )
    private val DECADES_MODERN = listOf("2012-2017", "2018-2021", "2022-2026")

    // BeatWall v27.4 — Serene, Traditional Prabhati & Temple Bhakti (ZERO rock/rap/tandav crossover!)
    private val SEEDS_SACRED = listOf(
        "artist:\"Bhikari Bal\"", "artist:\"Arabinda Muduli\"", "artist:\"Namita Agrawal\"",
        "Braj Mohan Odia bhajan", "Odia Jagannath bhajan", "Odia bhakti geeta",
        "artist:\"M. S. Subbulakshmi\"", "Uma Mohan Sanskrit", "Vishnu Sahasranamam",
        "artist:\"Anuradha Paudwal\" bhajan", "artist:\"Hariharan\" bhajan",
        "artist:\"Suresh Wadkar\" bhajan", "artist:\"Maithili Thakur\" bhajan",
        "S P Balasubrahmanyam devotional", "Annamayya Keerthanalu",
        "Ganesh Atharvashirsha", "Krishna bhajan", "Morning Prabhati bhajan"
    )

    // BeatWall v27.4 — Fierce, Cinematic & Goosebump Power Bhakti (ZERO slow traditional bhajan crossover!)
    private val SEEDS_SHAKTI_TANDAV = listOf(
        "Manoj Soni Rudra Bhasma", "Rudra Bhasma", "artist:\"Agam Aggarwal\"",
        "Samarpit The Band", "Aigiri Nandini", "Rudrashtakam",
        "Shiv Tandav Stotram", "Kaal Bhairav Ashtakam", "Mahishasura Mardini Stotram",
        "artist:\"Hansraj Raghuwanshi\"", "Narci Shiv", "artist:\"Nikhar Juneja\"",
        "Kailash Kher Shiv", "Shankar Mahadevan Shiv Tandav",
        "Sounds of Isha", "Aarambh Hai Prachand", "Namo Namo Shankara",
        "Deva Shree Ganesha", "Hanuman Chalisa rock"
    )

    // BeatWall v27.4 — Monsoon & Long Highway Drive Gems across Hindi, Odia & English
    private val SEEDS_MONSOON_DRIVE = listOf(
        "Barso Re A R Rahman", "Kabira Pritam", "Ilahi Yeh Jawaani",
        "Safarnama Tamasha", "Sawan Aaya Hai", "Tip Tip Barsa Paani",
        "Rim Jhim Gire Sawan", "Chaiyya Chaiyya", "Yun Hi Chala Chal",
        "Dil Chahta Hai", "Hairat Anjaana Anjaani", "Khwabon Ke Parindey",
        "Raag Megh Malhar", "Odia barsha song", "Odia romantic evergreen",
        "Humane Sagar romantic", "Coldplay Paradise", "OneRepublic Counting Stars",
        "Ed Sheeran Photograph", "A R Rahman monsoon acoustic"
    )

    private val SEEDS_CLASSICAL = listOf(
        // Pure Indian & Western classical masters — exact artist queries
        "artist:\"Hariprasad Chaurasia\"", "artist:\"Shivkumar Sharma\"", "artist:\"Nikhil Banerjee\"",
        "artist:\"Amjad Ali Khan\"", "artist:\"Bismillah Khan\"", "artist:\"L. Subramaniam\"",
        "artist:\"M. S. Subbulakshmi\"", "artist:\"Bhimsen Joshi\"", "artist:\"Zakir Hussain\"",
        "artist:\"Ravi Shankar\"", "Raghunath Panigrahi Odissi", "Bhubaneswari Mishra Odissi",
        "artist:\"Antonio Vivaldi\"", "artist:\"Johann Sebastian Bach\"", "artist:\"Wolfgang Amadeus Mozart\"",
        "artist:\"Ludwig van Beethoven\"", "artist:\"Frédéric Chopin\"", "artist:\"Claude Debussy\"",
        "artist:\"Ludovico Einaudi\"", "artist:\"Max Richter\""
    )

    // BeatWall v27.5 — Modern & Timeless Soulful Hindi (distinct from 2000s–2010s Gold nostalgia!)
    private val SEEDS_HINDI = listOf(
        "artist:\"Arijit Singh\"", "artist:\"Vishal Mishra\"", "artist:\"Amit Trivedi\"",
        "artist:\"Sachet-Parampara\"", "artist:\"Mithoon\"", "artist:\"Shreya Ghoshal\"",
        "artist:\"A.R. Rahman\"", "artist:\"Jubin Nautiyal\"", "artist:\"Darshan Raval\"",
        "artist:\"Aditya Rikhari\"", "artist:\"Anuv Jain\"", "artist:\"Armaan Malik\"",
        "artist:\"Papon\"", "artist:\"Shilpa Rao\"", "artist:\"B Praak\"",
        "artist:\"Asees Kaur\"", "artist:\"Stebin Ben\"", "artist:\"Sachin-Jigar\"",
        "artist:\"Jasleen Royal\"", "artist:\"Gajendra Verma\""
    )

    private val SEEDS_ODIA = listOf(
        // Exact Odia artists & cinema — zero English filler words
        "artist:\"Humane Sagar\"", "artist:\"Ira Mohanty\"", "artist:\"Tapu Mishra\"",
        "artist:\"Bibhu Kishore\"", "artist:\"Swayam Padhi\"", "artist:\"Kuldeep Pattanaik\"",
        "artist:\"Diptirekha Padhi\"", "artist:\"Ananya Sritam Nanda\"", "artist:\"Aseema Panda\"",
        "artist:\"Satyajeet Pradhan\"", "artist:\"Kumar Bapi\"", "artist:\"T. Souri\"",
        "artist:\"Akshaya Mohanty\"", "artist:\"Prafulla Kar\"", "artist:\"Goodly Rath\"",
        "artist:\"Prem Anand\"", "artist:\"Abhijit Majumdar\"", "Chocolate Odia",
        "Odia album", "Odia movie"
    )

    private val SEEDS_SAMBALPURI = listOf(
        // 100% Pure Sambalpuri artists & classics — ZERO English filler words!
        "artist:\"Mantu Chhuria\"", "artist:\"Umakanta Barik\"", "artist:\"Jitendra Haripal\"",
        "artist:\"Shantanu Sahu\"", "artist:\"Rukshana Bano\"", "artist:\"Nil Sagar\"",
        "artist:\"Archana Padhi\"", "artist:\"Krishna Patel\"", "artist:\"Aseema Panda\" Sambalpuri",
        "Rangabati", "Sefali Sambalpuri", "Dalkhai Sambalpuri",
        "Rasarkeli", "Sambalpuri", "Chumki Sambalpuri", "Rasia Sambalpuri"
    )

    // BeatWall v27.5 — South Cinema (Telugu & Tamil Mass + Melody + Folk, incl. KGF/Leo/Salaar/Devara/Kalki)
    private val SEEDS_SOUTH_FOLK = listOf(
        "artist:\"Anirudh Ravichander\"", "artist:\"Devi Sri Prasad\"", "artist:\"Thaman S\"",
        "artist:\"M. M. Keeravani\"", "artist:\"Ravi Basrur\"", "artist:\"Santhosh Narayanan\"",
        "artist:\"Sid Sriram\"", "artist:\"Yuvan Shankar Raja\"", "artist:\"Harris Jayaraj\"",
        "artist:\"Mani Sharma\"", "artist:\"Mangli\"", "artist:\"Ram Miriyala\"",
        "artist:\"Penchal Das\"", "artist:\"Rahul Sipligunj\"",
        "Devara Anirudh", "Leo Anirudh", "KGF Ravi Basrur", "Salaar Ravi Basrur",
        "Kalki 2898 AD", "Telangana Folk"
    )

    private val SEEDS_ENGLISH = listOf(
        // Kota-Era 2000s-2010s + High-Energy Modern Global English — exact artist queries
        "Lenka Everything at Once", "artist:\"Lenka\"", "artist:\"Britney Spears\"",
        "artist:\"Green Day\"", "artist:\"Madonna\"", "artist:\"Avril Lavigne\"",
        "artist:\"Katy Perry\"", "artist:\"Rihanna\"", "artist:\"Bruno Mars\"",
        "artist:\"Maroon 5\"", "artist:\"Shakira\"", "artist:\"Enrique Iglesias\"",
        "artist:\"Linkin Park\"", "artist:\"Coldplay\"", "artist:\"OneRepublic\"",
        "artist:\"Adele\"", "artist:\"Owl City\"", "artist:\"The Weeknd\"",
        "artist:\"Dua Lipa\"", "artist:\"Imagine Dragons\"", "artist:\"Post Malone\"",
        "artist:\"Billie Eilish\"", "artist:\"Glass Animals\"", "artist:\"Benson Boone\"",
        "artist:\"Sia\"", "artist:\"Fall Out Boy\""
    )

    private val SEEDS_GOLD_2000S = listOf(
        // Single-artist exact 2000s-2010s era queries across Hindi, English, Odia & Sambalpuri
        "artist:\"KK\" year:2000-2015", "artist:\"Pritam\" year:2004-2016",
        "artist:\"Atif Aslam\" year:2005-2016", "artist:\"Mohit Chauhan\" year:2006-2016",
        "artist:\"Sonu Nigam\" year:2000-2014", "artist:\"Shaan\" year:2000-2014",
        "artist:\"Shreya Ghoshal\" year:2002-2016", "artist:\"Vishal-Shekhar\" year:2003-2016",
        "artist:\"Himesh Reshammiya\" year:2005-2014", "artist:\"Lenka\" year:2008-2015",
        "artist:\"Britney Spears\" year:2000-2013", "artist:\"Green Day\" year:2000-2012",
        "artist:\"Linkin Park\" year:2000-2014", "artist:\"Avril Lavigne\" year:2002-2013",
        "artist:\"Humane Sagar\" year:2012-2018", "artist:\"Ira Mohanty\" year:2000-2015",
        "artist:\"Tapu Mishra\" year:2000-2015", "Chocolate Odia", "Sefali Sambalpuri"
    )

    // BeatWall v27.5 — All-Language Adrenaline Power Mix (Hindi + English + Telugu + Tamil peak anthems)
    private val SEEDS_ENERGETIC = listOf(
        "Zinda Bhaag Milkha", "Sultan Vishal-Shekhar", "Malhari Bajirao",
        "Kar Har Maidaan Fateh", "Chak De India", "Bhaag D K Bose",
        "Apna Time Aayega", "Sher Aaya Sher", "Zingaat Ajay-Atul",
        "Kala Chashma", "Badtameez Dil", "Jhoome Jo Pathaan",
        "Naatu Naatu", "Hukum Jailer Anirudh", "Vikram Title Track Anirudh",
        "Badass Leo Anirudh", "Fear Song Devara Anirudh", "Salaam Rocky Bhai KGF",
        "Sooreede Salaar", "Vaathi Coming", "Rowdy Baby", "Oo Antava",
        "Believer Imagine Dragons", "Thunder Imagine Dragons", "Numb Linkin Park",
        "In the End Linkin Park", "Hall of Fame The Script", "Eye of the Tiger",
        "Can't Hold Us Macklemore", "Unstoppable Sia", "Centuries Fall Out Boy",
        "Blinding Lights The Weeknd"
    )

    private val SEEDS_DJ_EDM = listOf(
        // Single-artist exact EDM & Indian DJ queries (zero multi-artist collisions)
        "artist:\"Avicii\"", "artist:\"Martin Garrix\"", "artist:\"Alan Walker\"",
        "artist:\"Kygo\"", "artist:\"David Guetta\"", "artist:\"Calvin Harris\"",
        "artist:\"Marshmello\"", "artist:\"Swedish House Mafia\"", "artist:\"Tiësto\"",
        "artist:\"Zedd\"", "artist:\"Nucleya\"", "artist:\"Ritviz\"",
        "artist:\"DJ Chetas\"", "artist:\"KSHMR\"", "artist:\"Lost Stories\"",
        "Bollywood DJ Remix"
    )

    private val SEEDS_UNPLUGGED = listOf(
        // Pure MTV Unplugged, Coke Studio & acoustic sessions
        "MTV Unplugged India", "Coke Studio India", "Arijit Singh Unplugged",
        "Pritam Unplugged", "Shreya Ghoshal Unplugged", "Papon Unplugged",
        "Mohit Chauhan Unplugged", "Sonu Nigam Unplugged", "A R Rahman Unplugged",
        "MTV Unplugged", "artist:\"When Chai Met Toast\"", "artist:\"Prateek Kuhad\"",
        "Odia Unplugged", "Tamil Unplugged"
    )

    private val SEEDS_SOOTHING = listOf(
        // Pure calm flute, piano, ambient & peaceful raga masters
        "artist:\"Ronu Majumdar\"", "artist:\"Nils Frahm\"", "artist:\"Erik Satie\"",
        "artist:\"Yiruma\"", "artist:\"Ludovico Einaudi\"", "artist:\"Ólafur Arnalds\"",
        "artist:\"Hariprasad Chaurasia\"", "artist:\"Max Richter\"",
        "Raag Yaman Flute", "Raag Darbari Kanada", "Raag Bageshri Flute",
        "Debussy Clair de Lune", "Chopin Nocturne", "Sanskrit Shanti Mantra",
        "Bansuri Meditation"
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
        // BeatWall v26.6: Circadian Wind-Down Bridge after 22:00 when enabled
        if (AuraPreferences.load(context).circadianWindDown && mins >= 22 * 60) {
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
        val route = SpotifyPrefsStore.getRecentAudioRouteContext(context)
        val vibe = when (window) {
            CircadianWindow.DAWN_WAKEUP -> if (route == "CAR") "Prabhati · Shakti Lift" else "Prabhati · Temple Bhakti"
            CircadianWindow.MORNING_FOCUS -> "Shakti · Raga · Crisp Hits"
            CircadianWindow.AFTERNOON_CRUISE -> "Odia · 2000s · Hindi Pop"
            CircadianWindow.EVENING_SURGE -> if (wTag == "Rain") "Monsoon · Long Drive" else "Power Mix · Odisha · Global"
            CircadianWindow.TWILIGHT_UNPLUGGED -> "Unplugged · Soulful Drive"
            CircadianWindow.SLEEP_SANCTUARY -> if (route == "CAR") "Night Highway Cruise" else "Night Calm · Sleep-Safe"
        }
        return "${window.label} · $wTag · $vibe"
    }

    fun buildRollPlan(context: Context, preset: MoodPreset): MoodRollPlan {
        val window = detectLiveWindow(context)
        val loc = LocationStore.load(context)
        val weather = WeatherClient.getCachedOrRefresh(context, loc.lat, loc.lon)
        val isRain = weather.sky == SkyWeather.RAIN || weather.sky == SkyWeather.THUNDERSTORM
        val dow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        val isWeekend = (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY)
        val audioRoute = SpotifyPrefsStore.getRecentAudioRouteContext(context)
        val isCar = (audioRoute == "CAR")
        val blendSlot = autoPilotBlendCursor++

        val weatherTag = when {
            weather.sky == SkyWeather.THUNDERSTORM -> "Storm"
            weather.sky == SkyWeather.RAIN -> "Rain"
            weather.tempC >= 36f -> "Hot"
            weather.tempC <= 16f -> "Cool"
            else -> "Clear"
        }

        val allowLong = when (preset) {
            MoodPreset.SACRED, MoodPreset.SHAKTI_TANDAV, MoodPreset.CLASSICAL, MoodPreset.SOOTHING -> true
            MoodPreset.AUTO_PILOT -> !isCar && window.allowLongPieces
            else -> false
        }
        val allowRemixes = preset == MoodPreset.DJ_EDM ||
            (preset == MoodPreset.AUTO_PILOT && window == CircadianWindow.EVENING_SURGE && (blendSlot % 3 == 2))

        val pool = ArrayList<String>()
        val isDndFocus = try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val f = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } catch (_: Throwable) {
            false
        }
        var autoBlendTag = ""

        when (preset) {
            MoodPreset.AUTO_PILOT -> {
                if (isDndFocus && !isCar) {
                    autoBlendTag = "DND Focus"
                    pool.addAll(SEEDS_SOOTHING.shuffled(rng).take(5))
                    pool.addAll(SEEDS_CLASSICAL.shuffled(rng).take(5))
                } else {
                    when (window) {
                        CircadianWindow.DAWN_WAKEUP -> {
                            if (isCar) {
                                autoBlendTag = "Dawn Drive · Prabhati + Shakti"
                                pool.addAll(SEEDS_SACRED.shuffled(rng).take(4))
                                pool.addAll(SEEDS_SHAKTI_TANDAV.shuffled(rng).take(4))
                            } else {
                                autoBlendTag = "Dawn · Prabhati & Raga"
                                pool.addAll(SEEDS_SACRED.shuffled(rng).take(7))
                                pool.addAll(listOf("Raag Bhairav bansuri", "Odissi classical raga", "Ahir Bhairav sitar"))
                            }
                        }
                        CircadianWindow.MORNING_FOCUS -> {
                            if (isWeekend) {
                                autoBlendTag = "Weekend Morning · Gold & Odia"
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                                pool.addAll(SEEDS_ODIA.shuffled(rng).take(4))
                                pool.addAll(SEEDS_MONSOON_DRIVE.shuffled(rng).take(3))
                            } else if (blendSlot % 2 == 0) {
                                autoBlendTag = "Morning · Shakti & Raga"
                                pool.addAll(SEEDS_SHAKTI_TANDAV.shuffled(rng).take(4))
                                pool.addAll(SEEDS_CLASSICAL.shuffled(rng).take(4))
                                pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(2))
                            } else {
                                autoBlendTag = "Morning · Crisp Melodies"
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(3))
                                pool.addAll(SEEDS_ODIA.shuffled(rng).take(3))
                            }
                        }
                        CircadianWindow.AFTERNOON_CRUISE -> {
                            if (isWeekend || blendSlot % 2 == 0) {
                                autoBlendTag = "Afternoon · Odia & 2000s Gold"
                                pool.addAll(SEEDS_ODIA.shuffled(rng).take(4))
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                                if (isWeekend) pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(3))
                            } else {
                                autoBlendTag = "Afternoon · Hindi & English"
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(4))
                                pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(4))
                                pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(2))
                            }
                        }
                        CircadianWindow.EVENING_SURGE -> {
                            if (isRain) {
                                autoBlendTag = "Monsoon Evening Drive"
                                pool.addAll(SEEDS_MONSOON_DRIVE.shuffled(rng).take(7))
                                pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(3))
                            } else {
                                when (blendSlot % 3) {
                                    0 -> {
                                        autoBlendTag = "Highway Power · Mixed + Shakti"
                                        pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(5))
                                        pool.addAll(SEEDS_SHAKTI_TANDAV.shuffled(rng).take(4))
                                        pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(3))
                                    }
                                    1 -> {
                                        autoBlendTag = "Odisha Pulse · Odia + Sambalpuri"
                                        pool.addAll(SEEDS_ODIA.shuffled(rng).take(4))
                                        pool.addAll(SEEDS_SAMBALPURI.shuffled(rng).take(4))
                                        pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                                    }
                                    else -> {
                                        autoBlendTag = "Global Surge · Pop + Bass + South"
                                        pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(4))
                                        pool.addAll(SEEDS_DJ_EDM.shuffled(rng).take(3))
                                        pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(3))
                                        pool.addAll(SEEDS_HINDI.shuffled(rng).take(2))
                                    }
                                }
                            }
                        }
                        CircadianWindow.TWILIGHT_UNPLUGGED -> {
                            autoBlendTag = "Twilight · Unplugged & Soul"
                            pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(5))
                            pool.addAll(SEEDS_HINDI.shuffled(rng).take(3))
                            pool.addAll(SEEDS_ODIA.shuffled(rng).take(3))
                        }
                        CircadianWindow.SLEEP_SANCTUARY -> {
                            if (isCar) {
                                // NEVER play drowsy lullabies while driving! Smooth, alert Night Highway Cruise
                                autoBlendTag = "Night Highway · Smooth Cruise"
                                pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(4))
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(3))
                                pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(2))
                            } else {
                                autoBlendTag = "Night Calm · Sleep-Safe"
                                pool.addAll(SEEDS_SOOTHING)
                            }
                        }
                    }
                    if (audioRoute == "BUDS" && window != CircadianWindow.SLEEP_SANCTUARY && window != CircadianWindow.DAWN_WAKEUP) {
                        pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(2))
                    }
                }
                if (isRain && !isDndFocus && window != CircadianWindow.SLEEP_SANCTUARY && window != CircadianWindow.EVENING_SURGE) {
                    pool.addAll(SEEDS_MONSOON_DRIVE.shuffled(rng).take(3))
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
            MoodPreset.SHAKTI_TANDAV -> pool.addAll(SEEDS_SHAKTI_TANDAV)
            MoodPreset.CLASSICAL -> {
                pool.addAll(SEEDS_CLASSICAL)
                if (window == CircadianWindow.DAWN_WAKEUP) pool.add("Raag Bhairav")
                if (window == CircadianWindow.EVENING_SURGE) pool.add("Raag Yaman")
                if (window == CircadianWindow.SLEEP_SANCTUARY) pool.add("Raag Darbari Kanada")
            }
            MoodPreset.SOOTHING -> pool.addAll(SEEDS_SOOTHING)
            MoodPreset.MONSOON_DRIVE -> pool.addAll(SEEDS_MONSOON_DRIVE)
        }

        // BeatWall v26.0 — Organic Graph-Hopping: weave up to 2 learned Taste-DNA artists for this mood
        val learnedArtists = SpotifyPrefsStore.getTopArtistsForMood(context, preset.id)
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
            MoodPreset.SACRED, MoodPreset.SHAKTI_TANDAV, MoodPreset.SAMBALPURI -> 8
            MoodPreset.ODIA, MoodPreset.SOUTH_FOLK, MoodPreset.CLASSICAL, MoodPreset.UNPLUGGED, MoodPreset.MONSOON_DRIVE -> 12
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
            val skipYear = seed.startsWith("artist:") || preset == MoodPreset.ENERGETIC || preset == MoodPreset.SAMBALPURI || preset == MoodPreset.ODIA
            val fullQuery = if (useYearFilter && !skipYear && !seed.contains("year:")) "$seed year:$era" else seed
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

        val modeTitle = if (preset == MoodPreset.AUTO_PILOT) {
            if (autoBlendTag.isNotBlank()) "$autoBlendTag ($weatherTag)" else "${window.label} ($weatherTag)"
        } else {
            preset.shortLabel
        }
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

    private val ENERGETIC_BLOCK_REGEX = Regex(
        """\b(acoustic|unplugged|lofi|lo-fi|slow|slowed|reprise|piano|lullaby|sad|ambient|sleep|meditation|instrumental|ballad|soft|chill|calm|agam\s*agba)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SAMBALPURI_VALID_REGEX = Regex(
        """(sambalpuri|rangabati|sefali|dalkhai|rasarkeli|rasar\s*keli|chumki|rasia|mantu\s*chhuria|umakanta|jitendra\s*haripal|shantanu\s*sahu|rukshana|nil\s*sagar|archana\s*padhi|krishna\s*patel|aseema\s*panda|humane\s*sagar|human\s*sagar|kuldeep\s*pattanaik|odia|odisha|kalahandi|bolangir|bargarh|sonepur|baja|nua\s*khai|nuakhai|jhula|bairi|tor\s+|mor\s+|mui\s+|tui\s+)""",
        RegexOption.IGNORE_CASE
    )

    private val LOUD_REMIX_BLOCK_REGEX = Regex(
        """\b(dj|remix|club\s*mix|party\s*mix|mashup|edm|bass\s*boosted|hardstyle|dubstep|phonk|trap\s*mix|item\s*song|heavy\s*metal|agam\s*agba)\b""",
        RegexOption.IGNORE_CASE
    )

    private val NON_ENGLISH_BLOCK_REGEX = Regex(
        """\b(bhajan|stotram|chalisa|aarti|sambalpuri|odia|bollywood|telugu|tamil|bhojpuri|punjabi|haryanvi|marathi|garba|dandiya|agam\s*agba)\b""",
        RegexOption.IGNORE_CASE
    )

    private val GENERAL_JUNK_BLOCK_REGEX = Regex(
        """\b(lofi\s*flip|nightcore|sped\s*up|slowed\s*\+?\s*reverb|gym\s*phonk|agam\s*agba)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SHAKTI_POWER_SIGNATURE_REGEX = Regex(
        """\b(rudra\s*bhasma|manoj\s*soni|agam\s*aggarwal|samarpit|aigiri\s*nandini|rudrashtakam|shiv\s*tandav|tandav|kaal\s*bhairav|mahishasura|hansraj\s*raghuwanshi|narci|nikhar\s*juneja|rock|metal|rap|aarambh)\b""",
        RegexOption.IGNORE_CASE
    )

    private val ODIA_BHAJAN_BLOCK_REGEX = Regex(
        """\b(bhajan|aarti|stotram|chalisa|stuti|kirtan|bhakti|jagannath|tarini|bhikari\s*bal|namita\s*agrawal|arabinda\s*muduli|braj\s*mohan)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SERENE_TEMPLE_SIGNATURE_REGEX = Regex(
        """\b(bhikari\s*bal|namita\s*agrawal|arabinda\s*muduli|anuradha\s*paudwal|suresh\s*wadkar|lullaby|sleep\s*mantra)\b""",
        RegexOption.IGNORE_CASE
    )

    /** BeatWall v27.4 — Zero-Leakage 14/14 post-search purity gate across every single mood preset. */
    fun isTrackAllowedForPreset(preset: MoodPreset, trackName: String, artistName: String, albumName: String): Boolean {
        val hay = "$trackName $artistName $albumName"
        if (GENERAL_JUNK_BLOCK_REGEX.containsMatchIn(hay)) return false
        return when (preset) {
            MoodPreset.SACRED -> isSacredTrackAllowed(trackName, artistName, albumName) && !SHAKTI_POWER_SIGNATURE_REGEX.containsMatchIn(hay)
            MoodPreset.SHAKTI_TANDAV -> isSacredTrackAllowed(trackName, artistName, albumName) && !SERENE_TEMPLE_SIGNATURE_REGEX.containsMatchIn(hay)
            MoodPreset.ENERGETIC, MoodPreset.DJ_EDM -> !ENERGETIC_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.SAMBALPURI -> SAMBALPURI_VALID_REGEX.containsMatchIn(hay) && !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.SOOTHING, MoodPreset.CLASSICAL, MoodPreset.UNPLUGGED -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.ENGLISH -> !NON_ENGLISH_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.ODIA -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !ODIA_BHAJAN_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.HINDI, MoodPreset.SOUTH_FOLK, MoodPreset.GOLD_2000S, MoodPreset.MONSOON_DRIVE -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.AUTO_PILOT -> true
        }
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
                !SHAKTI_POWER_SIGNATURE_REGEX.containsMatchIn(hay) &&
                Regex("""\b(bhajan|mantra|stotram|aarti|stuti|kirtan|jagannath|krishna|ram|narayan|vishnu|govinda|tarini|braj\s*mohan|bhikari\s*bal|namita\s*agrawal|arabinda\s*muduli|uma\s*mohan|subbulakshmi)\b""").containsMatchIn(hay)
            MoodPreset.SHAKTI_TANDAV -> isSacredTrackAllowed(trackName, artistName, albumName) &&
                !SERENE_TEMPLE_SIGNATURE_REGEX.containsMatchIn(hay) &&
                SHAKTI_POWER_SIGNATURE_REGEX.containsMatchIn(hay)
            MoodPreset.CLASSICAL -> Regex("""\b(raag|raga|sitar|bansuri|santoor|sarod|tabla|veena|carnatic|hindustani|odissi|flute|classical|chaurasia|shankar|zakir|shivkumar|bhimsen|ms\s*subbulakshmi)\b""").containsMatchIn(hay)
            MoodPreset.SAMBALPURI -> Regex("""\b(sambalpuri|rangabati|dalkhai|rasarkeli|mantu\s*chhuria|jitendra\s*haripal|umakanta|rukshana|shantanu\s*sahu|kalahandia|western\s*odisha)\b""").containsMatchIn(hay)
            MoodPreset.ODIA -> !ODIA_BHAJAN_BLOCK_REGEX.containsMatchIn(hay) &&
                Regex("""\b(odia|oriya|human\s*sagar|humane\s*sagar|akshaya\s*mohanty|aseema\s*panda|kuldeep\s*pattnaik|swayam\s*padhi|ira\s*mohanty|diptirekha|ananya\s*sritam|sefali|chocolate|abhijit\s*majumdar|prem\s*anand|goodly\s*rath)\b""").containsMatchIn(hay)
            MoodPreset.SOUTH_FOLK -> Regex("""\b(telugu|tamil|anirudh|devi\s*sri\s*prasad|thaman|keeravani|sid\s*sriram|mangli|folk|marfa|mass|pushpa|rrr|baahubali|vikram|leo|jailer|ala\s*vaikunthapurramuloo)\b""").containsMatchIn(hay)
            MoodPreset.ENGLISH -> Regex("""\b(lenka|britney|madonna|green\s*day|coldplay|imagine\s*dragons|onerepublic|linkin\s*park|ed\s*sheeran|the\s*weeknd|dua\s*lipa|billie\s*eilish|taylor\s*swift|maroon\s*5|bruno\s*mars|avicii|alan\s*walker)\b""").containsMatchIn(hay)
            MoodPreset.GOLD_2000S -> Regex("""\b(kk|sonu\s*nigam|shaan|atif\s*aslam|pritam|emraan|mohit\s*chauhan|shreya\s*ghoshal|sunidhi|vishal\s*shekhar|shankar\s*ehsaan\s*loy|himesh|rahat|roop\s*kumar|human\s*sagar|chocolate|lenka|green\s*day|britney)\b""").containsMatchIn(hay)
            MoodPreset.HINDI -> Regex("""\b(arijit|shreya|rahman|amit\s*trivedi|vishal\s*mishra|sachet|parampara|mithoon|jubin|darshan\s*raval|aditya\s*rikhari|anuv\s*jain|armaan\s*malik|papon|shilpa\s*rao|b\s*praak|sachin\s*jigar|bollywood|hindi)\b""").containsMatchIn(hay)
            MoodPreset.UNPLUGGED -> Regex("""\b(unplugged|acoustic|coke\s*studio|mtv|live\s*session|reprise|stripped|piano\s*version)\b""").containsMatchIn(hay)
            MoodPreset.DJ_EDM -> Regex("""\b(remix|edm|dj|club|mashup|house|trance|bass|drop|avicii|martin\s*garrix|david\s*guetta|calvin\s*harris|marshmello|nucleya|kshmr)\b""").containsMatchIn(hay)
            MoodPreset.SOOTHING -> Regex("""\b(lofi|ambient|sleep|calm|rain|piano|flute|instrumental|peaceful|meditation|relax|soothing|acoustic)\b""").containsMatchIn(hay)
            MoodPreset.ENERGETIC -> Regex("""\b(rock|anthem|workout|power|energy|narci|anirudh|imagine\s*dragons|linkin\s*park|green\s*day|eminem|skillet|mass|zinda|malhari|naatu|vikram|energetic)\b""").containsMatchIn(hay)
            MoodPreset.MONSOON_DRIVE -> Regex("""\b(barso|rain|monsoon|sawan|barsha|malhar|safarnama|kabira|ilahi|chaiyya|drive|highway|coastal)\b""").containsMatchIn(hay)
        }
    }

    /** BeatWall v27.4 — Genre-Matched Living Biome mapping (all 14 moods). */
    fun preferredBiomeForMood(preset: MoodPreset): WorldBiome? = when (preset) {
        MoodPreset.SACRED -> WorldBiome.ODISHA_BANYAN_GHAT
        MoodPreset.SHAKTI_TANDAV -> WorldBiome.VOLCANIC_CALDERA
        MoodPreset.CLASSICAL -> WorldBiome.KYOTO_TORII
        MoodPreset.SOOTHING -> WorldBiome.AURORA_FJORD
        MoodPreset.UNPLUGGED -> WorldBiome.HIMALAYAN_MONASTERY
        MoodPreset.DJ_EDM -> WorldBiome.VOLCANIC_CALDERA
        MoodPreset.ENERGETIC -> WorldBiome.FIREWATCH_LOOKOUT
        MoodPreset.SAMBALPURI -> WorldBiome.VALLEY_STAG
        MoodPreset.ODIA -> WorldBiome.COASTAL_OCEAN
        MoodPreset.SOUTH_FOLK -> WorldBiome.EMERALD_SAVANNA
        MoodPreset.HINDI -> WorldBiome.CAPPADOCIA_BALLOONS
        MoodPreset.ENGLISH -> WorldBiome.HIGHLAND_LOCH
        MoodPreset.GOLD_2000S -> WorldBiome.SAND_DUNES
        MoodPreset.MONSOON_DRIVE -> WorldBiome.COASTAL_OCEAN
        MoodPreset.AUTO_PILOT -> null
    }
}
