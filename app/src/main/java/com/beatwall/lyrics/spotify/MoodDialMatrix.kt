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
    val playlistQueries: List<String> = emptyList(),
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

    // BeatWall v28.0 — Balanced Multi-Deity Prabhati & Temple Bhakti Buckets
    private val SACRED_ODIA_JAGANNATH = listOf(
        "artist:\"Bhikari Bal\"", "artist:\"Arabinda Muduli\"", "artist:\"Namita Agrawal\"",
        "Braj Mohan Odia bhajan", "Odia Jagannath bhajan", "Odia bhakti geeta"
    )
    private val SACRED_GANESH_VISHNU = listOf(
        "artist:\"M. S. Subbulakshmi\"", "Uma Mohan Sanskrit", "Vishnu Sahasranamam",
        "Ganesh Atharvashirsha", "Annamayya Keerthanalu", "S P Balasubrahmanyam devotional"
    )
    private val SACRED_KRISHNA_RAM = listOf(
        "artist:\"Anuradha Paudwal\" bhajan", "artist:\"Hariharan\" bhajan",
        "artist:\"Suresh Wadkar\" bhajan", "artist:\"Maithili Thakur\" bhajan",
        "Achyutam Keshavam", "Krishna bhajan morning"
    )
    private val SEEDS_SACRED = SACRED_ODIA_JAGANNATH + SACRED_GANESH_VISHNU + SACRED_KRISHNA_RAM

    // BeatWall v28.0 — Balanced 6-Deity Fierce & Goosebump Shakti Tandav Buckets (Shiva + Ganesh + Hanuman + Vishnu/Narasimha + Ram + Devi)
    private val SHAKTI_SHIVA = listOf(
        "artist:\"Manoj Soni\"", "artist:\"Agam Aggarwal\"", "artist:\"Hansraj Raghuwanshi\"",
        "Kailash Kher Shiv", "Shankar Mahadevan Shiv", "Namo Namo Shankara"
    )
    private val SHAKTI_GANESH = listOf(
        "Deva Shree Ganesha Ajay-Atul", "Gajanana Sukhwinder Singh", "Mourya Re Shankar Mahadevan",
        "Shree Ganeshay Dheemahi Shankar Mahadevan", "Sukh Karta Dukh Harta", "Sindoor Lal Chadhayo"
    )
    private val SHAKTI_HANUMAN = listOf(
        "Aasman Ko Chukar Hanuman", "Hanuman Chalisa Shankar Mahadevan", "Bajrang Baan Agam Aggarwal",
        "Narci Hanuman", "Sankat Mochan Hanuman", "Hanuman Ashtak"
    )
    private val SHAKTI_VISHNU_NARASIMHA = listOf(
        "Ugram Veeram Narasimha", "Mahabharat Title Track Ajay-Atul", "Krishna Hai Vistaar",
        "Narayan Mil Jayega", "Achyutam Keshavam", "Govind Bolo Hari Gopal"
    )
    private val SHAKTI_RAM = listOf(
        "Ram Siya Ram Sachet-Parampara", "Mere Ghar Ram Aaye Hain", "Shri Ram Janki Baithe Hain",
        "Mangal Bhavan Amangal Hari", "Raghupati Raghav Raja Ram", "Jai Shri Ram Ajay-Atul"
    )
    private val SHAKTI_DEVI = listOf(
        "Aigiri Nandini", "Mahishasura Mardini Stotram", "Samarpit The Band",
        "Ya Devi Sarvabhuteshu", "Durga Stotram", "artist:\"Nikhar Juneja\""
    )
    private val SEEDS_SHAKTI_TANDAV = SHAKTI_SHIVA + SHAKTI_GANESH + SHAKTI_HANUMAN + SHAKTI_VISHNU_NARASIMHA + SHAKTI_RAM + SHAKTI_DEVI

    // BeatWall v28.0 — Balanced Multi-Language Monsoon & Long Highway Drive Buckets
    private val MONSOON_HINDI = listOf(
        "Barso Re A R Rahman", "Kabira Pritam", "Ilahi Yeh Jawaani",
        "Safarnama Tamasha", "Sawan Aaya Hai", "Chaiyya Chaiyya",
        "Yun Hi Chala Chal", "Dil Chahta Hai", "Khwabon Ke Parindey"
    )
    private val MONSOON_ODIA = listOf(
        "artist:\"Humane Sagar\"", "artist:\"Swayam Padhi\"", "artist:\"Kuldeep Pattanaik\"",
        "Odia barsha song", "Odia romantic evergreen"
    )
    private val MONSOON_ENGLISH = listOf(
        "artist:\"Coldplay\"", "artist:\"OneRepublic\"", "artist:\"Ed Sheeran\"",
        "artist:\"John Mayer\"", "artist:\"Passenger\""
    )
    private val SEEDS_MONSOON_DRIVE = MONSOON_HINDI + MONSOON_ODIA + MONSOON_ENGLISH

    // BeatWall v28.0 — Community Playlist Mining Queries (Unlocks 100% of Spotify's Human-Curated Catalog!)
    private fun playlistQueriesForPreset(preset: MoodPreset): List<String> = when (preset) {
        MoodPreset.SHAKTI_TANDAV -> listOf(
            "shiva ganesh hanuman powerful devotional",
            "agam aggarwal manoj soni devotional",
            "mahadev hanuman narasimha epic bhakti",
            "hindu powerful stotram devotional hits",
            "ganpati hanuman ram shakti songs"
        )
        MoodPreset.SACRED -> listOf(
            "odia jagannath bhajan bhikari bal",
            "morning prabhati bhajan hindi sanskrit",
            "namita agrawal arabinda muduli bhajan",
            "krishna ram ganesh peaceful bhajan",
            "sanskrit stotram morning temple bhakti"
        )
        MoodPreset.ENERGETIC -> listOf(
            "bollywood high energy gym workout hits",
            "telugu tamil mass elevation songs anirudh",
            "english workout motivational anthems",
            "indian high adrenaline driving songs"
        )
        MoodPreset.DJ_EDM -> listOf(
            "bollywood dj party remix hits",
            "edm festival bangers avicii garrix",
            "indian club bass drops nucleya"
        )
        MoodPreset.UNPLUGGED -> listOf(
            "mtv unplugged india acoustic hits",
            "coke studio india unplugged gems",
            "bollywood acoustic stripped soulful"
        )
        MoodPreset.HINDI -> listOf(
            "arijit singh vishal mishra soulful hindi",
            "modern bollywood romantic melodies",
            "amit trivedi mithoon soothing hindi"
        )
        MoodPreset.ODIA -> listOf(
            "odia romantic evergreen album songs",
            "humane sagar odia love hits",
            "odia modern melody songs"
        )
        MoodPreset.SAMBALPURI -> listOf(
            "sambalpuri hit songs mantu chhuria",
            "sambalpuri folk dance hits",
            "western odisha sambalpuri classics"
        )
        MoodPreset.SOUTH_FOLK -> listOf(
            "telugu tamil mass hits anirudh dsp",
            "tollywood kollywood blockbuster songs",
            "telugu folk hits mangli ram miriyala"
        )
        MoodPreset.ENGLISH -> listOf(
            "english pop rock all time hits",
            "coldplay imagine dragons weeknd hits",
            "feel good english pop classics"
        )
        MoodPreset.GOLD_2000S -> listOf(
            "2000s bollywood nostalgia hits kk sonu",
            "2000s hindi romantic classics emraan pritam",
            "golden 2000s bollywood evergreen"
        )
        MoodPreset.CLASSICAL -> listOf(
            "indian classical instrumental flute sitar",
            "hindustani carnatic morning raga",
            "western classical piano violin masterpieces"
        )
        MoodPreset.SOOTHING -> listOf(
            "peaceful piano ambient sleep calm",
            "soft instrumental flute night relax",
            "calm acoustic late night unwind"
        )
        MoodPreset.MONSOON_DRIVE -> listOf(
            "bollywood monsoon long drive songs",
            "hindi road trip highway cruise",
            "rainy day hindi odia romantic drive"
        )
        MoodPreset.AUTO_PILOT -> listOf(
            "bollywood feel good driving hits",
            "indian indie acoustic road trip",
            "modern hindi english chill drive"
        )
    }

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

        // BeatWall v28.0 — Guaranteed Multi-Facet Balanced Seed Picking (no single deity/language takeover!)
        val pickedSeeds = ArrayList<String>(6)
        when (preset) {
            MoodPreset.SHAKTI_TANDAV -> {
                // Guaranteed 6-deity balance on EVERY roll: Shiva + Ganesh + Hanuman + Vishnu/Narasimha + Ram + Devi
                pickedSeeds.add(SHAKTI_SHIVA[rng.nextInt(SHAKTI_SHIVA.size)])
                pickedSeeds.add(SHAKTI_GANESH[rng.nextInt(SHAKTI_GANESH.size)])
                pickedSeeds.add(SHAKTI_HANUMAN[rng.nextInt(SHAKTI_HANUMAN.size)])
                pickedSeeds.add(SHAKTI_VISHNU_NARASIMHA[rng.nextInt(SHAKTI_VISHNU_NARASIMHA.size)])
                pickedSeeds.add(SHAKTI_RAM[rng.nextInt(SHAKTI_RAM.size)])
                pickedSeeds.add(SHAKTI_DEVI[rng.nextInt(SHAKTI_DEVI.size)])
            }
            MoodPreset.SACRED -> {
                pickedSeeds.addAll(SACRED_ODIA_JAGANNATH.shuffled(rng).take(2))
                pickedSeeds.addAll(SACRED_GANESH_VISHNU.shuffled(rng).take(2))
                pickedSeeds.addAll(SACRED_KRISHNA_RAM.shuffled(rng).take(2))
            }
            MoodPreset.MONSOON_DRIVE -> {
                pickedSeeds.addAll(MONSOON_HINDI.shuffled(rng).take(3))
                pickedSeeds.addAll(MONSOON_ODIA.shuffled(rng).take(2))
                pickedSeeds.addAll(MONSOON_ENGLISH.shuffled(rng).take(1))
            }
            MoodPreset.ENERGETIC -> {
                val hindiE = SEEDS_ENERGETIC.take(12).shuffled(rng).take(2)
                val southE = SEEDS_ENERGETIC.drop(12).take(10).shuffled(rng).take(2)
                val engE = SEEDS_ENERGETIC.drop(22).shuffled(rng).take(2)
                pickedSeeds.addAll(hindiE)
                pickedSeeds.addAll(southE)
                pickedSeeds.addAll(engE)
            }
            else -> {
                val learnedArtists = SpotifyPrefsStore.getTopArtistsForMood(context, preset.id)
                val baseShuffled = pool.distinct().shuffled(rng)
                if (learnedArtists.isNotEmpty() && preset != MoodPreset.AUTO_PILOT) {
                    val hops = learnedArtists.shuffled(rng).take(1)
                    for (artist in hops) {
                        val clean = artist.replace("\"", "").trim()
                        if (clean.isNotBlank()) pickedSeeds.add("artist:\"$clean\"")
                    }
                }
                for (seed in baseShuffled) {
                    if (pickedSeeds.size >= 6) break
                    if (seed !in pickedSeeds) pickedSeeds.add(seed)
                }
            }
        }
        pickedSeeds.shuffle(rng)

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
                    Quad(42, 100, rng.nextInt(3), useYr, if (useYr) "2000-2016" else "All-Era")
                }
                1 -> {
                    val useYr = preset == MoodPreset.GOLD_2000S
                    Quad(24, 92, rng.nextInt(5), useYr, if (useYr) "2005-2015" else "All-Era")
                }
                else -> {
                    // BeatWall v28.0: NEVER bolt random 1970-1982 years onto modern/devotional queries (fixes Queen leak!)
                    val useYr = preset == MoodPreset.GOLD_2000S
                    val deepOff = 2 + rng.nextInt(maxOf(3, maxDeepOffset - 4))
                    Quad(10, 70, deepOff, useYr, if (useYr) "2000-2014" else "All-Era")
                }
            }
            val skipYear = seed.startsWith("artist:") || preset != MoodPreset.GOLD_2000S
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
        val plQueries = playlistQueriesForPreset(preset).shuffled(rng).take(3)
        return MoodRollPlan(
            preset = preset,
            window = window,
            weatherTag = weatherTag,
            pacingArc = pacingArc,
            queries = specs,
            playlistQueries = plQueries,
            dnaSummary = dna,
            allowLongPieces = allowLong,
            allowRemixes = allowRemixes
        )
    }

    private val HARD_JUNK_REGEX = Regex(
        """\b(karaoke|8d\s*audio|ringtone|tribute\s*to|made\s*famous\s*by|live\s+at|live\s+in|live\s+from|concert\s+version|cover\s+version)\b|\s-\s*live\b|\(live\)|\[live\]""",
        RegexOption.IGNORE_CASE
    )
    private val FAKE_UPLOAD_ARTIST_REGEX = Regex(
        """(\.wav|\.mp3|lofi|lo-fi|slowed|reverb|karaoke|ringtone|8d\s*audio|tribute|nightcore|sped\s*up)""",
        RegexOption.IGNORE_CASE
    )
    private val SLOWED_REMIX_REGEX = Regex(
        """\b(slowed|reverb|sped\s*up|lofi\s*flip|nightcore)\b""",
        RegexOption.IGNORE_CASE
    )
    private val TITLE_PAREN_REGEX = Regex("""\([^)]*\)|\[[^\]]*\]""")
    private val TITLE_DASH_TAIL_REGEX = Regex("""\s[-–—|:]\s.*$""")
    private val TITLE_NOISE_WORDS_REGEX = Regex(
        """\b(stotram|stotra|stuti|mantra|ashtakam|ashtak|chalisa|aarti|arti|bhajan|version|remix|live|unplugged|acoustic|reprise|slowed|reverb|official|audio|song|track|full|original|the|shri|sri|shree|om)\b"""
    )
    private val TITLE_NON_ALNUM_REGEX = Regex("""[^a-z0-9\s]""")

    fun isCleanArtist(artistName: String): Boolean {
        if (artistName.isBlank()) return false
        return !FAKE_UPLOAD_ARTIST_REGEX.containsMatchIn(artistName)
    }

    /** BeatWall v28.0 — Normalizes song title to its core root so 2 versions of Shiv Tandav / Rudrashtakam NEVER collide in one queue. */
    fun normalizeTitleRoot(rawTitle: String): String {
        var s = rawTitle.lowercase(Locale.US)
        s = TITLE_PAREN_REGEX.replace(s, " ")
        s = TITLE_DASH_TAIL_REGEX.replace(s, " ")
        s = TITLE_NOISE_WORDS_REGEX.replace(s, " ")
        s = TITLE_NON_ALNUM_REGEX.replace(s, " ")
        s = s.replace(Regex("""\bshiva\b"""), "shiv")
            .replace(Regex("""\bganesha\b"""), "ganesh")
            .replace(Regex("""\brudrashtaka\b"""), "rudrashtakam")
            .replace(Regex("""\btandava\b"""), "tandav")
            .replace(Regex("""\bmahishasura\s*mardini\b"""), "aigiri nandini")
        s = s.replace(Regex("""\s+"""), " ").trim()
        return if (s.length >= 3) s else rawTitle.lowercase(Locale.US).replace(Regex("""[^a-z0-9]"""), "")
    }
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

    /** Positive Indian devotional/epic grounding so Western rock (Queen) or random movie songs NEVER leak into Shakti Tandav. */
    private val SHAKTI_POSITIVE_GROUNDING_REGEX = Regex(
        """\b(shiv|shiva|rudra|mahakal|mahadev|bholenath|shankar|shankara|tandav|bhairav|ganesh|ganesha|ganpati|gajanana|mourya|hanuman|bajrang|sankat\s*mochan|maruti|narasimha|ugram\s*veeram|vishnu|narayan|narayana|krishna|govind|mahabharat|ram|rama|siya|raghupati|ayodhya|devi|durga|kali|aigiri|mahishasura|bhavani|amba|stotram|stotra|ashtakam|chalisa|mantra|stuti|bhasma|aarambh\s*hai\s*prachand|namo\s*namo|agam\s*aggarwal|manoj\s*soni|samarpit|hansraj\s*raghuwanshi|narci|nikhar\s*juneja|sounds\s*of\s*isha)\b""",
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
            MoodPreset.SHAKTI_TANDAV -> isSacredTrackAllowed(trackName, artistName, albumName) && !SERENE_TEMPLE_SIGNATURE_REGEX.containsMatchIn(hay) && SHAKTI_POSITIVE_GROUNDING_REGEX.containsMatchIn(hay)
            MoodPreset.ENERGETIC, MoodPreset.DJ_EDM -> !ENERGETIC_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.SAMBALPURI -> SAMBALPURI_VALID_REGEX.containsMatchIn(hay) && !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.SOOTHING, MoodPreset.CLASSICAL, MoodPreset.UNPLUGGED -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.ENGLISH -> !NON_ENGLISH_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.ODIA -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !ODIA_BHAJAN_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.HINDI, MoodPreset.SOUTH_FOLK, MoodPreset.GOLD_2000S, MoodPreset.MONSOON_DRIVE -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.AUTO_PILOT -> true
        }
    }

    // BeatWall v28.1 — Real Spotify Artist Genre Purity Shield (from batch GET /v1/artists?ids=...)
    private val GENRE_INDIAN_WHITELIST = Regex(
        """(indian|hindi|bollywood|filmi|desi|devotional|bhajan|hindu|mantra|odia|oriya|sambalpuri|bengali|marathi|punjabi|gujarati|tamil|telugu|malayalam|kannada|tollywood|kollywood|mollywood|sandalwood|carnatic|hindustani|classical|raga|qawwali|folk|bhangra|indipop)""",
        RegexOption.IGNORE_CASE
    )
    private val GENRE_WESTERN_ROCK_POP_BLOCK = Regex(
        """(classic rock|hard rock|glam rock|album rock|punk|heavy metal|death metal|thrash|country|k-pop|j-pop|reggaeton|latin|hip hop|gangster rap|trap|drill|edm|dubstep|house|techno)""",
        RegexOption.IGNORE_CASE
    )
    private val GENRE_LOUD_BLOCK = Regex(
        """(heavy metal|death metal|black metal|hardstyle|dubstep|phonk|drill|trap|edm|electro house|big room|rave|punk)""",
        RegexOption.IGNORE_CASE
    )
    private val GENRE_NON_ENGLISH_BLOCK = Regex(
        """(filmi|bollywood|tollywood|kollywood|mollywood|sandalwood|bhajan|devotional|odia|oriya|sambalpuri|bhojpuri|haryanvi|punjabi|marathi|gujarati|bengali|carnatic|hindustani)""",
        RegexOption.IGNORE_CASE
    )

    /** Uses real Spotify artist genres[] (batch-fetched via GET /v1/artists) to block genre leaks without penalizing untagged regional artists. */
    fun isArtistGenreAllowedForPreset(preset: MoodPreset, artistGenres: Set<String>): Boolean {
        if (artistGenres.isEmpty()) return true
        val joined = artistGenres.joinToString(" | ")
        val hasIndian = GENRE_INDIAN_WHITELIST.containsMatchIn(joined)
        return when (preset) {
            MoodPreset.SHAKTI_TANDAV, MoodPreset.SACRED -> {
                if (GENRE_WESTERN_ROCK_POP_BLOCK.containsMatchIn(joined) && !hasIndian) false else true
            }
            MoodPreset.ODIA, MoodPreset.SAMBALPURI -> {
                if (GENRE_WESTERN_ROCK_POP_BLOCK.containsMatchIn(joined) && !hasIndian) false else true
            }
            MoodPreset.CLASSICAL, MoodPreset.SOOTHING, MoodPreset.UNPLUGGED -> {
                !GENRE_LOUD_BLOCK.containsMatchIn(joined)
            }
            MoodPreset.ENGLISH -> {
                !GENRE_NON_ENGLISH_BLOCK.containsMatchIn(joined)
            }
            else -> true
        }
    }

    // BeatWall v28.1 — Sub-Bucket Classifier & Hard Quota Allocator for Multi-Faceted Moods
    private val BKT_SHIVA = Regex("""\b(shiv|shiva|rudra|mahakal|mahadev|bholenath|shankar|shankara|tandav|bhairav|bhasma|kedarnath|kaal\s*bhairav|nataraj)\b""", RegexOption.IGNORE_CASE)
    private val BKT_GANESH = Regex("""\b(ganesh|ganesha|ganpati|gajanana|mourya|morya|vinayak|vakratunda|atharvashirsha|siddhivinayak|bappa)\b""", RegexOption.IGNORE_CASE)
    private val BKT_HANUMAN = Regex("""\b(hanuman|bajrang|sankat\s*mochan|maruti|anjaneya|pavanputra|kesari\s*nandan)\b""", RegexOption.IGNORE_CASE)
    private val BKT_VISHNU = Regex("""\b(vishnu|narasimha|ugram\s*veeram|narayan|narayana|krishna|govind|govinda|madhav|achyutam|keshavam|hari|mahabharat|dwarkadhish|jagannath)\b""", RegexOption.IGNORE_CASE)
    private val BKT_RAM = Regex("""\b(ram|rama|siya|raghupati|ayodhya|raghunandan|janaki|ramayan|ramayana|shri\s*ram)\b""", RegexOption.IGNORE_CASE)
    private val BKT_DEVI = Regex("""\b(devi|durga|kali|aigiri|mahishasura|bhavani|amba|shakti|navdurga|chamunda|tarini|lakshmi|saraswati|maa)\b""", RegexOption.IGNORE_CASE)
    private val BKT_ODIA_SACRED = Regex("""\b(jagannath|kalia|srikhetra|puri|tarini|odia|bhikari\s*bal|namita\s*agrawal|arabinda\s*muduli|braj\s*mohan|chaka\s*akhi|neelachala)\b""", RegexOption.IGNORE_CASE)
    private val BKT_SOUTH = Regex("""\b(telugu|tamil|malayalam|kannada|anirudh|thaman|devi\s*sri\s*prasad|dsp|rahman|sid\s*sriram|yuvan|harris\s*jayaraj|sushin\s*shyam|hesam|gv\s*prakash|santhosh\s*narayanan|vikram|leo|jailer|kgf|salaar|rrr|pushpa|baahubali|kalki|devara|animal)\b""", RegexOption.IGNORE_CASE)
    private val BKT_ODIA = Regex("""\b(odia|odisha|sambalpuri|humane\s*sagar|human\s*sagar|aseema\s*panda|kuldeep\s*pattanaik|swayam\s*padhi|akshaya\s*mohanty|diptirekha|antaras|mantu\s*chhuria|gourav\s*anand|bhabani)\b""", RegexOption.IGNORE_CASE)
    private val BKT_ENGLISH = Regex("""\b(coldplay|imagine\s*dragons|the\s*weeknd|ed\s*sheeran|linkin\s*park|onerepublic|avicii|alan\s*walker|david\s*guetta|calvin\s*harris|marshmello|dua\s*lipa|maroon\s*5|taylor\s*swift|bruno\s*mars|post\s*malone|billie\s*eilish|hozier|cigarettes\s*after\s*sex|arctic\s*monkeys)\b""", RegexOption.IGNORE_CASE)

    fun classifyTrackBucket(preset: MoodPreset, trackName: String, artistName: String, albumName: String): String {
        val hay = "$trackName $artistName $albumName"
        return when (preset) {
            MoodPreset.SHAKTI_TANDAV -> when {
                BKT_GANESH.containsMatchIn(hay) -> "ganesh"
                BKT_HANUMAN.containsMatchIn(hay) -> "hanuman"
                BKT_VISHNU.containsMatchIn(hay) -> "vishnu"
                BKT_RAM.containsMatchIn(hay) -> "ram"
                BKT_DEVI.containsMatchIn(hay) -> "devi"
                BKT_SHIVA.containsMatchIn(hay) -> "shiva"
                else -> "epic_other"
            }
            MoodPreset.SACRED -> when {
                BKT_ODIA_SACRED.containsMatchIn(hay) -> "odia_jagannath"
                BKT_GANESH.containsMatchIn(hay) -> "ganesh"
                BKT_HANUMAN.containsMatchIn(hay) || BKT_RAM.containsMatchIn(hay) -> "hanuman_ram"
                BKT_VISHNU.containsMatchIn(hay) -> "krishna_vishnu"
                BKT_DEVI.containsMatchIn(hay) -> "devi"
                BKT_SHIVA.containsMatchIn(hay) -> "shiva"
                else -> "sanskrit_other"
            }
            MoodPreset.ENERGETIC -> when {
                BKT_SOUTH.containsMatchIn(hay) -> "south"
                BKT_ENGLISH.containsMatchIn(hay) -> "english"
                else -> "hindi"
            }
            MoodPreset.MONSOON_DRIVE -> when {
                BKT_ODIA.containsMatchIn(hay) -> "odia"
                BKT_SOUTH.containsMatchIn(hay) -> "south"
                BKT_ENGLISH.containsMatchIn(hay) -> "english"
                else -> "hindi"
            }
            else -> "default"
        }
    }

    /** Hard cap per sub-bucket in a queue so no single deity/language can hog a multi-faceted mood. */
    fun maxPerBucketForPreset(preset: MoodPreset, targetCount: Int): Int = when (preset) {
        MoodPreset.SHAKTI_TANDAV -> maxOf(4, (targetCount + 4) / 5)
        MoodPreset.SACRED -> maxOf(4, (targetCount + 4) / 5)
        MoodPreset.ENERGETIC -> maxOf(8, (targetCount * 45) / 100)
        MoodPreset.MONSOON_DRIVE -> maxOf(7, (targetCount * 42) / 100)
        else -> targetCount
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
