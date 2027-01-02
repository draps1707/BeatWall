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
    AUTO_PILOT("auto_pilot", "BeatFlow", "BeatFlow"),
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
    VEDIC_MANTRAS("vedic_mantras", "Vedic Mantras", "Vedic Mantras"),
    CLASSICAL("classical", "Raga & Classical", "Classical"),
    SOOTHING("soothing", "Night Calm & Sleep", "Night Calm"),
    MONSOON_DRIVE("monsoon_drive", "Monsoon & Long Drive", "Long Drive"),
    MASHUPS("mashups", "Bollywood Mashups", "Mashups");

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

/** BeatWall v30.5 — 14-Chapter Micro-Dissected 24-Hour Auto-Pilot (1–1.5 hr windows centered on real daily drives). */
enum class MicroSlot(
    val shortLabel: String,
    val parentWindow: CircadianWindow,
    val isSacredLocked: Boolean
) {
    PRE_DAWN("Pre-Dawn", CircadianWindow.DAWN_WAKEUP, true),
    SUNRISE_BHAKTI("Sunrise Bhakti", CircadianWindow.DAWN_WAKEUP, true),
    MORNING_SHAKTI_8AM("8 AM Duty · Sacred", CircadianWindow.MORNING_FOCUS, true),
    LATE_MORNING_SACRED("Late Morning Sacred", CircadianWindow.MORNING_FOCUS, true),
    MID_MORNING_CLARITY("Mid-Morning Clarity", CircadianWindow.AFTERNOON_CRUISE, false),
    MIDDAY_HOME_1PM("1 PM Homebound", CircadianWindow.AFTERNOON_CRUISE, false),
    POST_LUNCH_GROOVE("Post-Lunch Groove", CircadianWindow.AFTERNOON_CRUISE, false),
    AFTERNOON_LIFT("Afternoon Lift", CircadianWindow.AFTERNOON_CRUISE, false),
    EVENING_SAMBALPURI_5PM("5 PM Sambalpuri", CircadianWindow.EVENING_SURGE, false),
    SUNSET_SURGE("Sunset Surge", CircadianWindow.EVENING_SURGE, false),
    NIGHT_HOME_8PM("8 PM Night Home", CircadianWindow.EVENING_SURGE, false),
    POST_DINNER_UNPLUGGED("Post-Dinner Soul", CircadianWindow.TWILIGHT_UNPLUGGED, false),
    LATE_EVENING_CALM("Late Evening Calm", CircadianWindow.TWILIGHT_UNPLUGGED, false),
    DEEP_NIGHT_SLEEP("Deep Night", CircadianWindow.SLEEP_SANCTUARY, false)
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
    val allowRemixes: Boolean = false,
    val microSlot: MicroSlot = MicroSlot.MID_MORNING_CLARITY,
    val isRain: Boolean = false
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

    // BeatWall v31.4 — Balanced Multi-Deity Classic (45%) + New-Gen 2018–2026 (55%) Prabhati & Temple Bhakti Buckets
    private val SACRED_ODIA_JAGANNATH = listOf(
        "artist:\"Bhikari Bal\"", "artist:\"Arabinda Muduli\"", "artist:\"Namita Agrawal\" bhajan",
        "artist:\"Namita Agrawal\" Jagannath", "Braj Mohan Odia bhajan", "Odia Jagannath bhajan",
        "Rathayatra Odia bhajan", "Odia bhakti geeta"
    )
    private val SACRED_ODIA_NEW_GEN = listOf(
        "Humane Sagar Jagannath bhajan", "Swayam Padhi Jagannath bhajan",
        "Aseema Panda Jagannath bhajan", "Kuldeep Pattanaik Odia bhajan",
        "Maa Tarini bhajan Odia", "Maa Samaleswari bhajan",
        "Jagannath bhajan Odia year:2020-2026", "Odia bhakti song year:2021-2026"
    )
    private val SACRED_GANESH_VISHNU = listOf(
        "artist:\"M. S. Subbulakshmi\"", "Uma Mohan Sanskrit", "Vishnu Sahasranamam",
        "Ganesh Atharvashirsha", "Annamayya Keerthanalu", "Venkateswara Suprabhatam"
    )
    private val SACRED_KRISHNA_RAM = listOf(
        "artist:\"Anuradha Paudwal\" bhajan", "artist:\"Hariharan\" bhajan",
        "artist:\"Suresh Wadkar\" bhajan", "artist:\"Maithili Thakur\" bhajan",
        "Achyutam Keshavam", "Krishna bhajan morning"
    )
    private val SACRED_PAN_INDIA_NEW_GEN = listOf(
        "Jubin Nautiyal bhajan", "Vishal Mishra Ram Shiv bhajan",
        "Sachet Parampara bhajan", "Swasti Mehul bhajan",
        "Jaya Kishori bhajan", "Indresh Upadhyay bhajan",
        "Madhavas Rock Band Krishna", "Rishab Rikhiram Sharma sitar",
        "Hindi morning bhajan year:2021-2026", "Sanskrit stotram year:2021-2026"
    )
    private val SEEDS_SACRED = SACRED_ODIA_JAGANNATH + SACRED_ODIA_NEW_GEN + SACRED_GANESH_VISHNU + SACRED_KRISHNA_RAM + SACRED_PAN_INDIA_NEW_GEN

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

    // BeatWall v31.8.0 — Pure Ancient Vedic & Sanskrit Mantras (70% Fierce Goosebump Stotrams + 30% Unison Male Vedic Suktas)
    private val VEDIC_FIERCE_STOTRAMS = listOf(
        "Om Dim Dim Dimbita Ravana Shiva Dhyan", "Shiv Tandav Stotram Sanskrit",
        "Kalabhairava Ashtakam Sanskrit", "Rudrashtakam Sanskrit",
        "Ugram Veeram Maha Vishnum Narasimha", "Mahishasura Mardini Stotram Aigiri Nandini",
        "Narasimha Kavacham Sanskrit", "Batuk Bhairav Stotram",
        "Argala Stotram Durga", "Aditya Hridaya Stotram",
        "Nirvana Shatakam Chidananda Rupah", "Uma Maheshwara Stotram",
        "Lingashtakam Sanskrit", "Bilvashtakam Sanskrit"
    )
    private val VEDIC_CHORAL_SUKTAS = listOf(
        "Sri Rudram Namakam Chamakam Vedic", "Purusha Suktam Vedic chanting",
        "Narayana Suktam Vedic", "Durga Suktam Vedic chanting",
        "Mantra Pushpam Vedic", "Mahamrityunjaya Mantra Vedic chorus",
        "Ganapati Atharvashirsha Vedic", "Vishnu Sahasranamam Vedic"
    )
    private val SEEDS_VEDIC_MANTRAS = VEDIC_FIERCE_STOTRAMS + VEDIC_CHORAL_SUKTAS

    // BeatWall v31.7.11 — Upbeat Rhythmic Divine (20% variety for 7:30-9:30 AM Car Duty Drive; ZERO slow/sleepy ballads)
    private val UPBEAT_DIVINE_MORNING = listOf(
        "Hansraj Raghuwanshi Shiv", "Kailash Kher Bam Lahiri",
        "Shankar Mahadevan Shiva Tandav", "Sachet Parampara Shiv",
        "Har Har Shambhu Jeetu Sharma", "Bolo Har Har Har",
        "Jagannath energetic Odia bhajan", "Jay Jagannath upbeat Odia",
        "Hanuman Chalisa rock", "Narci Ram Hanuman"
    )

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
        MoodPreset.VEDIC_MANTRAS -> listOf(
            "vedic mantras sanskrit chanting powerful",
            "shiv tandav rudrashtakam kalabhairava stotram",
            "sri rudram purusha suktam vedic chanting",
            "narasimha ugram veeram mahishasura mardini stotram",
            "ancient sanskrit stotram mantra chorus"
        )
        MoodPreset.SHAKTI_TANDAV -> listOf(
            "shiva ganesh hanuman powerful devotional",
            "agam aggarwal manoj soni devotional",
            "mahadev hanuman narasimha epic bhakti",
            "hindu powerful stotram devotional hits",
            "ganpati hanuman ram shakti songs"
        )
        MoodPreset.SACRED -> listOf(
            "odia jagannath bhajan bhikari bal arabinda",
            "new odia jagannath maa tarini bhajan 2024 2025",
            "morning prabhati bhajan hindi sanskrit",
            "new hindi devotional bhajan 2024 2025",
            "sanskrit stotram aarti hindu bhakti"
        )
        MoodPreset.ENERGETIC -> listOf(
            "bollywood high energy gym workout hits",
            "telugu tamil mass elevation songs anirudh",
            "english workout motivational rock anthems",
            "punjabi bengali odia energetic dance hits"
        )
        MoodPreset.DJ_EDM -> listOf(
            "bollywood dj party remix hits",
            "edm festival bangers avicii garrix",
            "punjabi bollywood club bass dj remix"
        )
        MoodPreset.UNPLUGGED -> listOf(
            "mtv unplugged india acoustic hits",
            "coke studio india unplugged gems",
            "bollywood acoustic stripped soulful"
        )
        MoodPreset.HINDI -> listOf(
            "arijit singh vishal mishra shankar ehsaan loy hindi",
            "latest hindi indie emerging singers 2025 2026",
            "bollywood horror romantic hits raaz haunted 1920",
            "ayushmann khurrana palak muchhal anuv jain hindi"
        )
        MoodPreset.ODIA -> listOf(
            "latest odia songs 2025 2026 trending hits",
            "babushaan mohanty anubhav odia movie hit songs",
            "odia evergreen album songs humane sagar aseema panda",
            "best odia romantic melody hits amar gaan sefali"
        )
        MoodPreset.SAMBALPURI -> listOf(
            "latest sambalpuri hit songs 2025 2026 trending",
            "sambalpuri hit songs mantu chhuria umakanta",
            "western odisha sambalpuri folk dance classics"
        )
        MoodPreset.SOUTH_FOLK -> listOf(
            "latest telugu tamil trending hits 2025 2026",
            "allu arjun prabhas vijay rajinikanth mass hits",
            "sita ramam hi nanna telugu tamil romantic melodies",
            "telugu folk hits mangli ram miriyala anirudh dsp"
        )
        MoodPreset.ENGLISH -> listOf(
            "english pop rock all time hits",
            "latin spanish party hits despacito bailando con calma",
            "coldplay imagine dragons weeknd enrique shakira hits",
            "2000s 2010s english pop anthems"
        )
        MoodPreset.GOLD_2000S -> listOf(
            "emraan hashmi best songs jannat awarapan murder",
            "bollywood horror movie romantic songs raaz 1920 haunted",
            "2000s bollywood nostalgia hits kk sonu shankar ehsaan loy",
            "golden 2000s bollywood evergreen pritam mohit suri"
        )
        MoodPreset.CLASSICAL -> listOf(
            "indian classical instrumental flute sitar odissi",
            "hindustani carnatic raga chaurasia shivkumar",
            "noteworthy orchestral classical masterpieces mozart vivaldi",
            "western classical instrumental piano violin beethoven"
        )
        MoodPreset.SOOTHING -> listOf(
            "ocean waves rain forest sleep ambient",
            "peaceful sleep piano nature sounds",
            "forest birds gentle rain sleep calm"
        )
        MoodPreset.MONSOON_DRIVE -> listOf(
            "bollywood monsoon long drive songs",
            "hindi road trip highway cruise",
            "rainy day hindi odia romantic drive"
        )
        MoodPreset.MASHUPS -> listOf(
            "dj chetas bollywood mashup hits",
            "kiran kamath bollywood mashup 2010s",
            "bollywood love party mashup medley"
        )
        MoodPreset.AUTO_PILOT -> listOf(
            "bollywood feel good driving hits",
            "indian indie acoustic road trip",
            "modern hindi english chill drive"
        )
    }

    private val SEEDS_WESTERN_ORCHESTRAL_ENERGETIC = listOf(
        "Rimsky-Korsakov Scheherazade Festival at Baghdad",
        "Vivaldi Four Seasons Summer Presto",
        "Vivaldi Four Seasons Winter Allegro",
        "Mozart Turkish March Rondo Alla Turca",
        "Brahms Hungarian Dance No 5",
        "Rossini William Tell Overture Finale",
        "Beethoven Symphony No 5 Allegro",
        "Tchaikovsky 1812 Overture Finale",
        "Tchaikovsky Swan Lake Finale",
        "Carl Orff O Fortuna Carmina Burana",
        "Bizet Carmen Toreador Song"
    )

    private val SEEDS_CLASSICAL = listOf(
        // BeatWall v31.9.3: Energetic Western Orchestral + Crisp Indian Ragas (zero sleepy solo piano!)
        "Raag Bhairav bansuri", "Raag Ahir Bhairav sitar", "Raag Desh santoor",
        "Raag Pahadi flute", "Raag Yaman sitar",
        "artist:\"Hariprasad Chaurasia\"", "artist:\"Shivkumar Sharma\"",
        "artist:\"Amjad Ali Khan\"", "artist:\"Bismillah Khan\"", "artist:\"L. Subramaniam\"",
        "artist:\"Zakir Hussain\"", "artist:\"Ravi Shankar\"",
        "Raghunath Panigrahi Odissi", "Bhubaneswari Mishra Odissi"
    ) + SEEDS_WESTERN_ORCHESTRAL_ENERGETIC

    // BeatWall v27.5 — Modern & Timeless Soulful Hindi (distinct from 2000s–2010s Gold nostalgia!)
    private val SEEDS_HINDI = listOf(
        "artist:\"Arijit Singh\"", "artist:\"Vishal Mishra\"", "artist:\"Amit Trivedi\"",
        "artist:\"Sachet-Parampara\"", "artist:\"Mithoon\"", "artist:\"Shreya Ghoshal\"",
        "artist:\"A.R. Rahman\"", "artist:\"Jubin Nautiyal\"", "artist:\"Darshan Raval\"",
        "artist:\"Aditya Rikhari\"", "artist:\"Anuv Jain\"", "artist:\"Armaan Malik\"",
        "artist:\"Papon\"", "artist:\"Shilpa Rao\"", "artist:\"B Praak\"",
        "artist:\"Asees Kaur\"", "artist:\"Stebin Ben\"", "artist:\"Sachin-Jigar\"",
        "artist:\"Jasleen Royal\"", "artist:\"Gajendra Verma\"",
        "artist:\"Shankar-Ehsaan-Loy\"", "artist:\"Ayushmann Khurrana\"",
        "artist:\"Palak Muchhal\"", "artist:\"KK\"",
        "Haunted 3D songs", "1920 Evil Returns songs", "Bhool Bhulaiyaa songs",
        "Raaz songs", "Khamoshiyan songs", "Aashiqui 2 songs", "Rockstar songs",
        "latest hindi indie songs 2025 2026"
    )

    private val SEEDS_ODIA = listOf(
        // Exact Odia artists & cinema — zero English filler words
        "artist:\"Humane Sagar\"", "artist:\"Ira Mohanty\"", "artist:\"Tapu Mishra\"",
        "artist:\"Bibhu Kishore\"", "artist:\"Swayam Padhi\"", "artist:\"Kuldeep Pattanaik\"",
        "artist:\"Diptirekha Padhi\"", "artist:\"Ananya Sritam Nanda\"", "artist:\"Aseema Panda\"",
        "artist:\"Satyajeet Pradhan\"", "artist:\"Kumar Bapi\"", "artist:\"T. Souri\"",
        "artist:\"Akshaya Mohanty\"", "artist:\"Prafulla Kar\"", "artist:\"Goodly Rath\"",
        "artist:\"Prem Anand\"", "artist:\"Abhijit Majumdar\"",
        "artist:\"Malay Mishra\"", "artist:\"Baidyanath Dash\"",
        "Sundargarh Ra Salman Khan Odia", "Babushaan Mohanty Odia songs",
        "Sister Sridevi Odia", "Daman Odia song", "Romeo The Lover Boy Odia",
        "Local Toka Love Chokha Odia", "Chocolate Odia", "Amar Gaan Odia",
        "Sefali Odia", "Anubhav Mohanty Odia hit songs", "Sabyasachi Odia songs",
        "Nabama Sreni Jhia Odia", "Odia upbeat hit songs",
        "Odia retro evergreen hits", "latest odia hit songs 2025 2026"
    )

    private val SEEDS_SAMBALPURI = listOf(
        // 100% Pure Sambalpuri artists & classics — ZERO English filler words!
        "artist:\"Mantu Chhuria\"", "artist:\"Umakanta Barik\"", "artist:\"Jitendra Haripal\"",
        "artist:\"Shantanu Sahu\"", "artist:\"Rukshana Bano\"", "artist:\"Nil Sagar\"",
        "artist:\"Archana Padhi\"", "artist:\"Krishna Patel\"", "artist:\"Aseema Panda\" Sambalpuri",
        "Rangabati", "Sefali Sambalpuri", "Dalkhai Sambalpuri",
        "Rasarkeli", "Sambalpuri", "Chumki Sambalpuri", "Rasia Sambalpuri",
        "latest sambalpuri songs 2025 2026", "Amar Gaan Sambalpuri"
    )

    // BeatWall v27.5 — South Cinema (Telugu & Tamil Mass + Melody + Folk, incl. KGF/Leo/Salaar/Devara/Kalki)
    private val SEEDS_SOUTH_FOLK = listOf(
        "artist:\"Anirudh Ravichander\"", "artist:\"Devi Sri Prasad\"", "artist:\"Thaman S\"",
        "artist:\"M. M. Keeravani\"", "artist:\"Ravi Basrur\"", "artist:\"Santhosh Narayanan\"",
        "artist:\"Sid Sriram\"", "artist:\"Yuvan Shankar Raja\"", "artist:\"Harris Jayaraj\"",
        "artist:\"Mani Sharma\"", "artist:\"Mangli\"", "artist:\"Ram Miriyala\"",
        "artist:\"Penchal Das\"", "artist:\"Rahul Sipligunj\"",
        "Devara Anirudh", "Leo Anirudh", "KGF Ravi Basrur", "Salaar Ravi Basrur",
        "Pushpa 2 Allu Arjun", "Ala Vaikunthapurramuloo", "Baahubali Keeravani",
        "RRR Keeravani", "Vikram Jailer Anirudh", "Sita Ramam Telugu",
        "Hi Nanna Telugu", "Arjun Reddy Telugu", "96 Tamil",
        "Kalki 2898 AD", "latest telugu tamil hits 2025 2026"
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
        "artist:\"Sia\"", "artist:\"Fall Out Boy\"",
        "Despacito Luis Fonsi Daddy Yankee", "Con Calma Daddy Yankee",
        "Bailando Enrique Iglesias", "Mi Gente J Balvin",
        "Gasolina Daddy Yankee", "Danza Kuduro Don Omar",
        "Hips Don't Lie Shakira", "Taki Taki DJ Snake"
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
        "artist:\"Tapu Mishra\" year:2000-2015", "Chocolate Odia", "Sefali Sambalpuri",
        "artist:\"Shankar-Ehsaan-Loy\" year:2000-2015", "Emraan Hashmi Jannat Awarapan",
        "Murder 2 Emraan Hashmi", "Gangster Woh Lamhe Pritam",
        "Raaz Haunted 3D 1920 Evil Returns", "Bhool Bhulaiyaa Pritam",
        "Tum Mile Crook Pritam", "Babushaan Odia movie hits"
    )

    // BeatWall v28.6 — 8-Language High-Adrenaline Powerhouse (Hindi + English + Tamil + Telugu + Odia + Sambalpuri + Bengali + Punjabi)
    private val ENERGETIC_HINDI = listOf(
        "Zinda Bhaag Milkha", "Sultan Vishal-Shekhar", "Malhari Bajirao",
        "Kar Har Maidaan Fateh", "Chak De India", "Apna Time Aayega",
        "Zingaat Ajay-Atul", "Badtameez Dil", "Jhoome Jo Pathaan", "Sher Khul Gaye"
    )
    private val ENERGETIC_SOUTH = listOf(
        "Naatu Naatu", "Hukum Jailer Anirudh", "Vikram Title Track Anirudh",
        "Badass Leo Anirudh", "Fear Song Devara Anirudh", "Salaam Rocky Bhai KGF",
        "Vaathi Coming", "Rowdy Baby", "Oo Antava", "Marana Mass Petta"
    )
    private val ENERGETIC_ENGLISH = listOf(
        "Believer Imagine Dragons", "Thunder Imagine Dragons", "Numb Linkin Park",
        "In the End Linkin Park", "Hall of Fame The Script", "Eye of the Tiger",
        "Can't Hold Us Macklemore", "Unstoppable Sia", "Centuries Fall Out Boy",
        "Blinding Lights The Weeknd"
    )
    private val ENERGETIC_REGIONAL_POWER = listOf(
        // Odia + Sambalpuri + Bengali + Punjabi adrenaline bangers
        "Rangabati Sambalpuri", "Dalkhai Sambalpuri Mantu Chhuria", "Sefali Sambalpuri",
        "Odia dance hit Abhijit Majumdar", "Humane Sagar Odia fast hit",
        "Fossils Rupam Islam Bengali rock", "Paglu Jeet Gannguli Bengali",
        "Boshonto Eshe Geche Bengali", "Challenge Nibi Na Sala Bengali",
        "Dhol Jageero Da Panjabi MC", "Amplifier Imran Khan", "Proper Patola Diljit",
        "Kala Chashma Badshah", "Mundian To Bach Ke", "Born To Shine Diljit Dosanjh"
    )
    private val SEEDS_ENERGETIC = ENERGETIC_HINDI + ENERGETIC_SOUTH + ENERGETIC_ENGLISH + ENERGETIC_REGIONAL_POWER

    // BeatWall v28.6 — Dedicated 2010–2016+ Golden-Era Bollywood Mashups
    private val SEEDS_MASHUPS = listOf(
        "DJ Chetas Mashup", "DJ Kiran Kamath Mashup", "Kiran Kamath Love Mashup",
        "DJ NYK Mashup", "DJ Lijo Mashup", "DJ Angel Bollywood Mashup",
        "DJ Shadow Dubai Mashup", "DJ Notorious Bollywood Mashup",
        "Bollywood Love Mashup T-Series", "Bollywood Party Mashup Sony Music",
        "90s Bollywood Mashup", "2000s Bollywood Mashup",
        "Valentine Mashup Bollywood", "Arijit Singh Mashup DJ Chetas",
        "Emraan Hashmi Mashup", "Atif Aslam Mashup"
    )

    private val SEEDS_DJ_EDM = listOf(
        // Single-artist exact EDM & Indian DJ queries (zero multi-artist collisions)
        "artist:\"Avicii\"", "artist:\"Martin Garrix\"", "artist:\"Alan Walker\"",
        "artist:\"Kygo\"", "artist:\"David Guetta\"", "artist:\"Calvin Harris\"",
        "artist:\"Marshmello\"", "artist:\"Swedish House Mafia\"", "artist:\"Tiësto\"",
        "artist:\"Zedd\"", "artist:\"Nucleya\"", "artist:\"Ritviz\"",
        "artist:\"DJ Chetas\"", "artist:\"KSHMR\"", "artist:\"Lost Stories\"",
        "Con Calma Daddy Yankee", "Mi Gente J Balvin", "Gasolina Daddy Yankee",
        "Danza Kuduro Don Omar", "Pepas Farruko", "Bollywood DJ Remix"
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
        // BeatWall v28.6 — 100% Pure Calm Instrumentals & Nature Soundscapes (Sea, Forest, Rain, Birds, Sleep Piano — ZERO vocals, ZERO concert ragas!)
        "Ocean Waves Sleep Soundscape", "Sea Waves Gentle Night",
        "Forest Rain Birds Peaceful", "Birdsong Forest Morning Calm",
        "Gentle Rain Nature Sleep", "Ambient Forest Stream Water",
        "artist:\"Max Richter\" Sleep", "artist:\"Nils Frahm\" Piano",
        "artist:\"Erik Satie\" Gymnopédie", "artist:\"Yiruma\" Piano",
        "artist:\"Ludovico Einaudi\" Piano", "artist:\"Ólafur Arnalds\" Ambient",
        "artist:\"Brian Eno\" Ambient", "Soft Acoustic Guitar Sleep Instrumental",
        "Peaceful Ambient Sleep Piano"
    )

    private val SEEDS_WEATHER_RAIN = listOf(
        "Raag Megh Malhar", "Miyan Ki Malhar", "Bollywood monsoon melody",
        "Odia barsha song", "Rabindra Sangeet barsha", "Ilaiyaraaja rain melody",
        "A R Rahman monsoon acoustic"
    )

    /** BeatWall v30.5 — Detects the active 1–1.5 hr MicroSlot across the 24-hour cycle. */
    private fun microSlotForMinutes(
        mins: Int,
        isCar: Boolean,
        isDnd: Boolean,
        circadianWindDown: Boolean
    ): MicroSlot {
        if (!isCar && isDnd && (mins >= 21 * 60 || mins < 4 * 60 + 30)) {
            return MicroSlot.DEEP_NIGHT_SLEEP
        }
        if (!isCar && circadianWindDown && mins >= 22 * 60 + 30) {
            return MicroSlot.DEEP_NIGHT_SLEEP
        }
        return when {
            mins in (4 * 60 + 30) until (6 * 60) -> MicroSlot.PRE_DAWN
            mins in (6 * 60) until (7 * 60 + 30) -> MicroSlot.SUNRISE_BHAKTI
            mins in (7 * 60 + 30) until (9 * 60 + 30) -> MicroSlot.MORNING_SHAKTI_8AM
            mins in (9 * 60 + 30) until (10 * 60 + 30) -> MicroSlot.LATE_MORNING_SACRED
            mins in (10 * 60 + 30) until (12 * 60 + 15) -> MicroSlot.MID_MORNING_CLARITY
            mins in (12 * 60 + 15) until (13 * 60 + 45) -> MicroSlot.MIDDAY_HOME_1PM
            mins in (13 * 60 + 45) until (15 * 60 + 15) -> MicroSlot.POST_LUNCH_GROOVE
            mins in (15 * 60 + 15) until (16 * 60 + 30) -> MicroSlot.AFTERNOON_LIFT
            mins in (16 * 60 + 30) until (18 * 60) -> MicroSlot.EVENING_SAMBALPURI_5PM
            mins in (18 * 60) until (19 * 60 + 15) -> MicroSlot.SUNSET_SURGE
            mins in (19 * 60 + 15) until (20 * 60 + 45) -> MicroSlot.NIGHT_HOME_8PM
            mins in (20 * 60 + 45) until (22 * 60) -> MicroSlot.POST_DINNER_UNPLUGGED
            mins in (22 * 60) until (23 * 60 + 15) -> MicroSlot.LATE_EVENING_CALM
            else -> MicroSlot.DEEP_NIGHT_SLEEP
        }
    }

    fun detectMicroSlot(context: Context): MicroSlot {
        val cal = Calendar.getInstance()
        val mins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val isCar = SpotifyPrefsStore.getRecentAudioRouteContext(context) == "CAR"
        val isDnd = try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } catch (_: Throwable) {
            false
        }
        return microSlotForMinutes(mins, isCar, isDnd, AuraPreferences.load(context).circadianWindDown)
    }

    /** BeatWall v31.9.3 — Next-Slot Lookahead: if within 30 min of next slot boundary, pre-warm for the upcoming slot! */
    fun detectMicroSlotForPrewarm(context: Context): MicroSlot {
        val cal = Calendar.getInstance()
        val nowMins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val futureMins = (nowMins + 30) % (24 * 60)
        val isCar = SpotifyPrefsStore.getRecentAudioRouteContext(context) == "CAR"
        val isDnd = try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } catch (_: Throwable) {
            false
        }
        val windDown = AuraPreferences.load(context).circadianWindDown
        val cur = microSlotForMinutes(nowMins, isCar, isDnd, windDown)
        val upcoming = microSlotForMinutes(futureMins, isCar, isDnd, windDown)
        return if (upcoming != cur) upcoming else cur
    }

    fun detectLiveWindow(context: Context): CircadianWindow {
        return detectMicroSlot(context).parentWindow
    }

    fun getLiveWidgetSubtitle(context: Context): String {
        val slot = detectMicroSlot(context)
        val loc = LocationStore.load(context)
        val weather = WeatherClient.getCachedOrRefresh(context, loc.lat, loc.lon)
        val wTag = when {
            weather.sky == SkyWeather.RAIN || weather.sky == SkyWeather.THUNDERSTORM -> "Rain"
            weather.tempC >= 36f -> "Warm"
            weather.tempC <= 16f -> "Cool"
            else -> "Clear"
        }
        val isCar = SpotifyPrefsStore.getRecentAudioRouteContext(context) == "CAR"
        val highEnergy = SpotifyPrefsStore.isHighEnergyBiasEnabled(context)
        val vibe = when (slot) {
            MicroSlot.PRE_DAWN -> "Prabhati · Raag Bhairav & Bhakti"
            MicroSlot.SUNRISE_BHAKTI -> "Energetic Bhakti · Jagannath"
            MicroSlot.MORNING_SHAKTI_8AM -> if (isCar) "8 AM Duty · Vedic & Shakti" else "Morning Shakti · Stotram"
            MicroSlot.LATE_MORNING_SACRED -> "Energetic Bhakti · Raag Bhairav"
            MicroSlot.MID_MORNING_CLARITY -> if (highEnergy) "Work Pulse · Multi-Lang" else "Acoustic · Smooth Hindi"
            MicroSlot.MIDDAY_HOME_1PM -> "Upbeat 2000s · Odia · Hindi"
            MicroSlot.POST_LUNCH_GROOVE -> "High-Energy · Multi-Lang"
            MicroSlot.AFTERNOON_LIFT -> "Power Mix · South · English"
            MicroSlot.EVENING_SAMBALPURI_5PM -> if (wTag == "Rain") "Monsoon · Sambalpuri Pulse" else "Sambalpuri · Odisha Groove"
            MicroSlot.SUNSET_SURGE -> if (wTag == "Rain" && !highEnergy) "Monsoon Drive · Unplugged" else "Power Mix · South · Hindi"
            MicroSlot.NIGHT_HOME_8PM -> "Upbeat Drive · 2000s · Hits"
            MicroSlot.POST_DINNER_UNPLUGGED -> if (highEnergy) "Study & Drive · Upbeat Mix" else "Unplugged · Soulful Hindi"
            MicroSlot.LATE_EVENING_CALM -> if (isCar || highEnergy) "Night Study & Cruise · Upbeat" else "Soft Acoustic · Classical"
            MicroSlot.DEEP_NIGHT_SLEEP -> if (isCar) "Alert Night Highway" else "Sleep Sanctuary · 35m Arc"
        }
        return "${slot.shortLabel} · $wTag · $vibe"
    }

    /** BeatWall v31.9.3 — Micro-slot-aware community playlist queries honoring High-Energy Bias & Morning Energetic Bhakti. */
    private fun autoPilotPlaylistQueries(slot: MicroSlot, isCar: Boolean, isRain: Boolean, highEnergyBias: Boolean = true): List<String> {
        if (slot.isSacredLocked) {
            return when (slot) {
                MicroSlot.PRE_DAWN -> listOf("energetic morning bhajan odia jagannath", "raag bhairav morning bansuri sitar", "upbeat hindu stotram shiv hanuman morning")
                MicroSlot.SUNRISE_BHAKTI -> listOf("energetic odia jagannath maa tarini bhajan", "upbeat shiv ganesh hanuman bhajan hits", "agam aggarwal shiv tandav morning shakti", "powerful sunrise hindu stotram bhakti")
                MicroSlot.MORNING_SHAKTI_8AM -> if (isCar) {
                    listOf(
                        "shiv tandav rudrashtakam agam aggarwal",
                        "energetic shakti stotram hanuman chalisa rock",
                        "kailash kher hansraj raghuwanshi shiv devotional",
                        "upbeat jagannath shiv bhakti songs"
                    )
                } else {
                    listOf("shiv tandav rudrashtakam agam aggarwal", "energetic morning shakti stotram hanuman chalisa", "upbeat hindi odia jagannath shiv bhajan")
                }
                else -> listOf("energetic morning hindu bhakti bhajan hindi odia", "upbeat shiv krishna hanuman stotram", "raag bhairav morning classical instrumental")
            }
        }
        if (isRain && !highEnergyBias && (slot == MicroSlot.EVENING_SAMBALPURI_5PM || slot == MicroSlot.SUNSET_SURGE || slot == MicroSlot.NIGHT_HOME_8PM)) {
            return listOf("bollywood monsoon rain driving songs", "rainy evening hindi romantic unplugged", "odia barsha romantic melody hits")
        }
        return when (slot) {
            MicroSlot.MID_MORNING_CLARITY -> if (highEnergyBias) {
                listOf("bollywood upbeat feel good hits", "english pop upbeat driving workout", "odia upbeat hit songs sambalpuri", "south indian telugu tamil energetic hits")
            } else {
                listOf("indian acoustic indie chill morning", "soft bollywood soothing melodies", "odia melodious romantic songs")
            }
            MicroSlot.MIDDAY_HOME_1PM -> listOf("2000s bollywood upbeat dance hits", "odia evergreen upbeat hit songs", "energetic hindi driving hits")
            MicroSlot.POST_LUNCH_GROOVE -> listOf("bollywood upbeat party driving hits", "english pop upbeat hits", "odia upbeat hits sambalpuri")
            MicroSlot.AFTERNOON_LIFT -> listOf("bollywood energetic feel good hits", "south indian telugu tamil mass beats", "english pop rock upbeat driving")
            MicroSlot.EVENING_SAMBALPURI_5PM -> listOf(
                "sambalpuri hit songs mantu chhuria umakanta",
                "sambalpuri dance folk hits rangabati",
                "western odisha sambalpuri superhits"
            )
            MicroSlot.SUNSET_SURGE -> listOf(
                "bollywood energetic highway driving hits",
                "south indian mass beats telugu tamil",
                "english workout upbeat hits"
            )
            MicroSlot.NIGHT_HOME_8PM -> listOf(
                "bollywood energetic night drive hits",
                "2000s bollywood evergreen dance hits",
                "english upbeat night driving pop"
            )
            MicroSlot.POST_DINNER_UNPLUGGED -> if (highEnergyBias) {
                listOf("bollywood upbeat study drive hits", "2000s bollywood feel good hits", "english upbeat pop rock hits", "odia upbeat hit songs")
            } else {
                listOf("bollywood unplugged acoustic night", "arijit singh shreya ghoshal soulful", "odia unplugged soft melodies")
            }
            MicroSlot.LATE_EVENING_CALM -> if (isCar || highEnergyBias) {
                listOf("bollywood energetic night drive hits", "english upbeat synth pop driving", "2000s bollywood road trip hits")
            } else {
                listOf("indian acoustic sleep calm night", "bansuri santoor peaceful night raga", "soft piano ambient night")
            }
            MicroSlot.DEEP_NIGHT_SLEEP -> if (isCar) {
                listOf("late night highway drive bollywood", "english synth pop night driving", "2000s bollywood road trip")
            } else {
                listOf("deep sleep peaceful piano rain", "indian flute bansuri sleep meditation", "ambient calm instrumental sleep")
            }
            else -> listOf("bollywood upbeat feel good driving hits", "english upbeat pop rock road trip")
        }
    }

    fun buildRollPlan(context: Context, preset: MoodPreset, overrideMicroSlot: MicroSlot? = null): MoodRollPlan {
        val microSlot = overrideMicroSlot ?: detectMicroSlot(context)
        val window = microSlot.parentWindow
        val highEnergyBias = SpotifyPrefsStore.isHighEnergyBiasEnabled(context)
        val loc = LocationStore.load(context)
        val weather = WeatherClient.getCachedOrRefresh(context, loc.lat, loc.lon)
        val isRain = weather.sky == SkyWeather.RAIN || weather.sky == SkyWeather.THUNDERSTORM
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
            MoodPreset.SACRED, MoodPreset.SHAKTI_TANDAV, MoodPreset.CLASSICAL, MoodPreset.SOOTHING, MoodPreset.MASHUPS -> true
            MoodPreset.AUTO_PILOT -> !isCar && window.allowLongPieces
            else -> false
        }
        val allowRemixes = preset == MoodPreset.DJ_EDM || preset == MoodPreset.MASHUPS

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
                if (isDndFocus && !isCar && !microSlot.isSacredLocked) {
                    autoBlendTag = "DND Focus"
                    pool.addAll(SEEDS_SOOTHING.shuffled(rng).take(5))
                    pool.addAll(SEEDS_CLASSICAL.shuffled(rng).take(5))
                } else {
                    when (microSlot) {
                        MicroSlot.PRE_DAWN -> {
                            autoBlendTag = "Pre-Dawn · Energetic Bhakti & Bhairav"
                            pool.addAll(SEEDS_SHAKTI_TANDAV.shuffled(rng).take(5))
                            pool.addAll(SEEDS_SACRED.shuffled(rng).take(4))
                            pool.addAll(listOf("Raag Bhairav bansuri", "Raag Ahir Bhairav sitar"))
                        }
                        MicroSlot.SUNRISE_BHAKTI -> {
                            autoBlendTag = if (isCar) "Sunrise Drive · Energetic Bhakti" else "Sunrise · Energetic Bhakti"
                            pool.addAll(SEEDS_SHAKTI_TANDAV.shuffled(rng).take(5))
                            pool.addAll(SEEDS_SACRED.shuffled(rng).take(5))
                        }
                        MicroSlot.MORNING_SHAKTI_8AM -> {
                            // BeatWall v31.9.3: 7:30-9:30 AM ALWAYS Energetic Vedic & Shakti Tandav (Car + Buds)
                            if (isCar) {
                                autoBlendTag = "8 AM Duty · Vedic & Shakti"
                                pool.addAll(VEDIC_FIERCE_STOTRAMS.shuffled(rng).take(4))
                                pool.addAll(VEDIC_CHORAL_SUKTAS.shuffled(rng).take(1))
                                pool.addAll(SEEDS_SHAKTI_TANDAV.shuffled(rng).take(5))
                            } else {
                                autoBlendTag = "Morning Shakti · Energetic Bhakti"
                                pool.addAll(SEEDS_SHAKTI_TANDAV.shuffled(rng).take(6))
                                pool.addAll(SEEDS_SACRED.shuffled(rng).take(4))
                            }
                        }
                        MicroSlot.LATE_MORNING_SACRED -> {
                            autoBlendTag = "Late Morning · Energetic Bhakti & Bhairav"
                            pool.addAll(SEEDS_SHAKTI_TANDAV.shuffled(rng).take(6))
                            pool.addAll(SEEDS_SACRED.shuffled(rng).take(3))
                            pool.add("Raag Bhairav bansuri")
                        }
                        MicroSlot.MID_MORNING_CLARITY -> {
                            if (highEnergyBias) {
                                autoBlendTag = if (isCar) "Mid-Morning · Upbeat Drive" else "Mid-Morning · Work Pulse"
                                pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(4))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(3))
                                pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(2))
                                pool.addAll(SEEDS_ODIA.shuffled(rng).take(2))
                                pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(2))
                            } else if (isCar) {
                                autoBlendTag = "Mid-Morning · Crisp Drive"
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(4))
                                pool.addAll(SEEDS_ODIA.shuffled(rng).take(3))
                            } else {
                                autoBlendTag = "Mid-Morning · Acoustic Clarity"
                                pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(5))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(4))
                                pool.addAll(SEEDS_CLASSICAL.shuffled(rng).take(2))
                            }
                        }
                        MicroSlot.MIDDAY_HOME_1PM -> {
                            autoBlendTag = if (isCar) "1 PM Home · Upbeat 2000s & Odia" else "Midday · Upbeat Gold & Odia"
                            pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                            pool.addAll(SEEDS_ODIA.shuffled(rng).take(3))
                            pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(3))
                            pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(2))
                        }
                        MicroSlot.POST_LUNCH_GROOVE -> {
                            autoBlendTag = "Post-Lunch · High-Energy Mix"
                            pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(3))
                            pool.addAll(SEEDS_HINDI.shuffled(rng).take(3))
                            pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(3))
                            pool.addAll(SEEDS_ODIA.shuffled(rng).take(2))
                            pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(2))
                        }
                        MicroSlot.AFTERNOON_LIFT -> {
                            autoBlendTag = if (isCar) "Afternoon Lift · Upbeat Drive" else "Afternoon · High-Energy Lift"
                            pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(4))
                            pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(3))
                            pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(3))
                            pool.addAll(SEEDS_ODIA.shuffled(rng).take(2))
                        }
                        MicroSlot.EVENING_SAMBALPURI_5PM -> {
                            if (isRain) {
                                autoBlendTag = "5 PM Monsoon · Sambalpuri Pulse"
                                pool.addAll(SEEDS_SAMBALPURI.shuffled(rng).take(6))
                                pool.addAll(SEEDS_ODIA.shuffled(rng).take(3))
                                pool.addAll(SEEDS_MONSOON_DRIVE.shuffled(rng).take(2))
                            } else {
                                autoBlendTag = "5 PM · Sambalpuri Pulse"
                                pool.addAll(SEEDS_SAMBALPURI.shuffled(rng).take(9))
                                pool.addAll(SEEDS_ODIA.shuffled(rng).take(3))
                            }
                        }
                        MicroSlot.SUNSET_SURGE -> {
                            if (isRain && !highEnergyBias) {
                                autoBlendTag = "Sunset Monsoon · Long Drive"
                                pool.addAll(SEEDS_MONSOON_DRIVE.shuffled(rng).take(7))
                                pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(4))
                            } else if (blendSlot % 2 == 0) {
                                autoBlendTag = "Sunset Surge · Power & South"
                                pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(5))
                                pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(4))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(3))
                            } else {
                                autoBlendTag = "Sunset · Global & Bass"
                                pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(4))
                                pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(4))
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                            }
                        }
                        MicroSlot.NIGHT_HOME_8PM -> {
                            if (isRain && !highEnergyBias) {
                                autoBlendTag = "8 PM Rain · Night Long Drive"
                                pool.addAll(SEEDS_MONSOON_DRIVE.shuffled(rng).take(6))
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                                pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(3))
                            } else {
                                autoBlendTag = if (isCar) "8 PM Home · Upbeat Drive & 2000s" else "Evening · Upbeat Hindi & Global"
                                pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(3))
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(3))
                                pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(3))
                            }
                        }
                        MicroSlot.POST_DINNER_UNPLUGGED -> {
                            if (highEnergyBias) {
                                autoBlendTag = if (isCar) "Night Cruise · Upbeat Mix" else "Evening Study · High-Energy Mix"
                                pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(3))
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(3))
                                pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(3))
                                pool.addAll(SEEDS_ODIA.shuffled(rng).take(2))
                                pool.addAll(SEEDS_SOUTH_FOLK.shuffled(rng).take(2))
                            } else {
                                autoBlendTag = if (isCar) "Night Cruise · Unplugged & Gold" else "Post-Dinner · Unplugged Soul"
                                pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(6))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(4))
                                pool.addAll(SEEDS_ODIA.shuffled(rng).take(3))
                            }
                        }
                        MicroSlot.LATE_EVENING_CALM -> {
                            if (isCar || highEnergyBias) {
                                autoBlendTag = if (isCar) "Late Night · Alert Highway" else "Late Study · Upbeat Drive"
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                                pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(4))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(3))
                                pool.addAll(SEEDS_ENERGETIC.shuffled(rng).take(2))
                            } else {
                                autoBlendTag = "Late Evening · Acoustic Calm"
                                pool.addAll(SEEDS_UNPLUGGED.shuffled(rng).take(5))
                                pool.addAll(SEEDS_SOOTHING.shuffled(rng).take(5))
                            }
                        }
                        MicroSlot.DEEP_NIGHT_SLEEP -> {
                            if (isCar) {
                                // NEVER play drowsy lullabies while driving! Alert Night Highway Cruise
                                autoBlendTag = "Night Highway · Alert Cruise"
                                pool.addAll(SEEDS_GOLD_2000S.shuffled(rng).take(4))
                                pool.addAll(SEEDS_HINDI.shuffled(rng).take(4))
                                pool.addAll(SEEDS_ENGLISH.shuffled(rng).take(4))
                            } else {
                                autoBlendTag = "Sleep Sanctuary · Calm"
                                pool.addAll(SEEDS_SOOTHING)
                            }
                        }
                    }
                    // BeatWall v31.9.3: Removed hidden BUDS Unplugged injection! Optional 1-in-8 energetic Western orchestral cameo in daytime Buds BeatFlow.
                    if (audioRoute == "BUDS" &&
                        (microSlot == MicroSlot.MID_MORNING_CLARITY || microSlot == MicroSlot.POST_LUNCH_GROOVE || microSlot == MicroSlot.AFTERNOON_LIFT) &&
                        rng.nextInt(8) == 0
                    ) {
                        pool.add(SEEDS_WESTERN_ORCHESTRAL_ENERGETIC[rng.nextInt(SEEDS_WESTERN_ORCHESTRAL_ENERGETIC.size)])
                    }
                }
                if (isRain && !highEnergyBias && !isDndFocus && !microSlot.isSacredLocked &&
                    microSlot != MicroSlot.DEEP_NIGHT_SLEEP &&
                    microSlot != MicroSlot.EVENING_SAMBALPURI_5PM &&
                    microSlot != MicroSlot.SUNSET_SURGE &&
                    microSlot != MicroSlot.NIGHT_HOME_8PM
                ) {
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
            MoodPreset.VEDIC_MANTRAS -> pool.addAll(SEEDS_VEDIC_MANTRAS)
            MoodPreset.CLASSICAL -> {
                pool.addAll(SEEDS_CLASSICAL)
                if (window == CircadianWindow.DAWN_WAKEUP) pool.add("Raag Bhairav")
                if (window == CircadianWindow.EVENING_SURGE) pool.add("Raag Yaman")
                if (window == CircadianWindow.SLEEP_SANCTUARY) pool.add("Raag Darbari Kanada")
            }
            MoodPreset.SOOTHING -> pool.addAll(SEEDS_SOOTHING)
            MoodPreset.MONSOON_DRIVE -> pool.addAll(SEEDS_MONSOON_DRIVE)
            MoodPreset.MASHUPS -> pool.addAll(SEEDS_MASHUPS)
        }

        // BeatWall v28.0 — Guaranteed Multi-Facet Balanced Seed Picking (no single deity/language takeover!)
        val pickedSeeds = ArrayList<String>(6)
        when {
            preset == MoodPreset.AUTO_PILOT && microSlot == MicroSlot.MORNING_SHAKTI_8AM && isCar -> {
                // BeatWall v31.8.0: Guaranteed 50% Pure Vedic Mantras (Pure Vedic Opener!) + 50% High-Energy Shakti Tandav
                val fierceShuffled = VEDIC_FIERCE_STOTRAMS.shuffled(rng)
                pickedSeeds.add(fierceShuffled[0])
                pickedSeeds.add(fierceShuffled[1])
                pickedSeeds.add(VEDIC_CHORAL_SUKTAS[rng.nextInt(VEDIC_CHORAL_SUKTAS.size)])
                pickedSeeds.add(SHAKTI_SHIVA[rng.nextInt(SHAKTI_SHIVA.size)])
                pickedSeeds.add(SHAKTI_HANUMAN[rng.nextInt(SHAKTI_HANUMAN.size)])
                val deviOrGanesh = if (rng.nextBoolean()) SHAKTI_DEVI else SHAKTI_GANESH
                pickedSeeds.add(deviOrGanesh[rng.nextInt(deviOrGanesh.size)])
            }
            preset == MoodPreset.VEDIC_MANTRAS -> {
                // Guaranteed 70/30 split on EVERY roll: 4 Fierce Goosebump Stotrams (Track #1 opener) + 2 Unison Male Vedic Suktas
                pickedSeeds.addAll(VEDIC_FIERCE_STOTRAMS.shuffled(rng).take(4))
                pickedSeeds.addAll(VEDIC_CHORAL_SUKTAS.shuffled(rng).take(2))
            }
            preset == MoodPreset.SHAKTI_TANDAV -> {
                // Guaranteed 6-deity balance on EVERY roll: Shiva + Ganesh + Hanuman + Vishnu/Narasimha + Ram + Devi
                pickedSeeds.add(SHAKTI_SHIVA[rng.nextInt(SHAKTI_SHIVA.size)])
                pickedSeeds.add(SHAKTI_GANESH[rng.nextInt(SHAKTI_GANESH.size)])
                pickedSeeds.add(SHAKTI_HANUMAN[rng.nextInt(SHAKTI_HANUMAN.size)])
                pickedSeeds.add(SHAKTI_VISHNU_NARASIMHA[rng.nextInt(SHAKTI_VISHNU_NARASIMHA.size)])
                pickedSeeds.add(SHAKTI_RAM[rng.nextInt(SHAKTI_RAM.size)])
                pickedSeeds.add(SHAKTI_DEVI[rng.nextInt(SHAKTI_DEVI.size)])
            }
            preset == MoodPreset.SACRED -> {
                pickedSeeds.addAll(SACRED_ODIA_JAGANNATH.shuffled(rng).take(2))
                pickedSeeds.addAll(SACRED_GANESH_VISHNU.shuffled(rng).take(2))
                pickedSeeds.addAll(SACRED_KRISHNA_RAM.shuffled(rng).take(2))
            }
            preset == MoodPreset.MONSOON_DRIVE -> {
                pickedSeeds.addAll(MONSOON_HINDI.shuffled(rng).take(3))
                pickedSeeds.addAll(MONSOON_ODIA.shuffled(rng).take(2))
                pickedSeeds.addAll(MONSOON_ENGLISH.shuffled(rng).take(1))
            }
            preset == MoodPreset.ENERGETIC -> {
                pickedSeeds.addAll(ENERGETIC_HINDI.shuffled(rng).take(2))
                pickedSeeds.addAll(ENERGETIC_SOUTH.shuffled(rng).take(2))
                pickedSeeds.addAll(ENERGETIC_ENGLISH.shuffled(rng).take(1))
                pickedSeeds.addAll(ENERGETIC_REGIONAL_POWER.shuffled(rng).take(2))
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
            MoodPreset.SACRED, MoodPreset.SHAKTI_TANDAV, MoodPreset.VEDIC_MANTRAS, MoodPreset.SAMBALPURI -> 8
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
        val plQueries = if (preset == MoodPreset.AUTO_PILOT) {
            autoPilotPlaylistQueries(microSlot, isCar, isRain, highEnergyBias).shuffled(rng).take(3)
        } else {
            playlistQueriesForPreset(preset).shuffled(rng).take(3)
        }
        return MoodRollPlan(
            preset = preset,
            window = window,
            weatherTag = weatherTag,
            pacingArc = pacingArc,
            queries = specs,
            playlistQueries = plQueries,
            dnaSummary = dna,
            allowLongPieces = allowLong,
            allowRemixes = allowRemixes,
            microSlot = microSlot,
            isRain = isRain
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
        """\b(stotram|stotra|stuti|mantra|ashtakam|ashtak|chalisa|aarti|arti|bhajan|version|remix|mix|live|unplugged|acoustic|reprise|slowed|reverb|remastered|official|audio|song|track|full|original|from|feat|ft|dialogue|theme|2020|2021|2022|2023|2024|2025|2026|the|shri|sri|shree|om)\b"""
    )
    private val TITLE_NON_ALNUM_REGEX = Regex("""[^a-z0-9\s]""")

    fun isCleanArtist(artistName: String): Boolean {
        if (artistName.isBlank()) return false
        return !FAKE_UPLOAD_ARTIST_REGEX.containsMatchIn(artistName)
    }

    private val NORM_SHIVA_REGEX = Regex("""\bshiva\b""")
    private val NORM_GANESHA_REGEX = Regex("""\bganesha\b""")
    private val NORM_RUDRASHTAKA_REGEX = Regex("""\brudrashtaka\b""")
    private val NORM_TANDAVA_REGEX = Regex("""\btandava\b""")
    private val NORM_MAHISHASURA_REGEX = Regex("""\bmahishasura\s*mardini\b""")
    private val NORM_WHITESPACE_REGEX = Regex("""\s+""")
    private val NORM_NON_ALNUM_COMPACT_REGEX = Regex("""[^a-z0-9]""")

    /** BeatWall v28.0 — Normalizes song title to its core root so 2 versions of Shiv Tandav / Rudrashtakam NEVER collide in one queue. */
    fun normalizeTitleRoot(rawTitle: String): String {
        var s = rawTitle.lowercase(Locale.US)
        s = TITLE_PAREN_REGEX.replace(s, " ")
        s = TITLE_DASH_TAIL_REGEX.replace(s, " ")
        s = TITLE_NOISE_WORDS_REGEX.replace(s, " ")
        s = TITLE_NON_ALNUM_REGEX.replace(s, " ")
        s = NORM_SHIVA_REGEX.replace(s, "shiv")
        s = NORM_GANESHA_REGEX.replace(s, "ganesh")
        s = NORM_RUDRASHTAKA_REGEX.replace(s, "rudrashtakam")
        s = NORM_TANDAVA_REGEX.replace(s, "tandav")
        s = NORM_MAHISHASURA_REGEX.replace(s, "aigiri nandini")
        s = NORM_WHITESPACE_REGEX.replace(s, " ").trim()
        return if (s.length >= 3) s else NORM_NON_ALNUM_COMPACT_REGEX.replace(rawTitle.lowercase(Locale.US), "")
    }
    /** BeatWall v31.0 — 365-Day Holiday/Christmas Block (zero exceptions, even Dec 24–25). */
    private val HOLIDAY_REGEX = Regex(
        """\b(christmas|krishmas|xmas|jingle\s*bells?|santa\s*claus|silent\s*night|holy\s*night|feliz\s*navidad|mistletoe|merry\s*christmas|carol|carols|yuletide|noel|rudolph|frosty\s*the\s*snowman)\b""",
        RegexOption.IGNORE_CASE
    )

    /** BeatWall v31.0 — Blocks Arabic/Urdu, Cyrillic, Japanese, Chinese, Korean & Thai scripts globally while keeping Latin (English + Spanish/Latin + Classical), Devanagari, Odia & South Indian scripts untouched. */
    private val UNIVERSAL_FOREIGN_SCRIPT_REGEX = Regex(
        """[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF\u0400-\u04FF\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF\u0E00-\u0E7F]"""
    )

    /** BeatWall v31.0 — Blocks church liturgical vocals in Classical while keeping Mozart Turkish March & Rimsky-Korsakov Festival at Baghdad 100% safe. */
    private val CLASSICAL_CHURCH_VOCAL_BLOCK_REGEX = Regex(
        """\b(mass\s+in|requiem|ave\s+maria|messiah|cantata|oratorio|chorale|stabat\s+mater|magnificat|te\s+deum|kyrie|agnus\s+dei|christmas\s+oratorio)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isCleanTrack(name: String, durationMs: Long, allowLongPieces: Boolean, allowRemixes: Boolean = false, preset: MoodPreset? = null): Boolean {
        if (name.isBlank()) return false
        if (HARD_JUNK_REGEX.containsMatchIn(name)) return false
        if (!allowRemixes && SLOWED_REMIX_REGEX.containsMatchIn(name)) return false
        if (HOLIDAY_REGEX.containsMatchIn(name)) return false
        if (UNIVERSAL_FOREIGN_SCRIPT_REGEX.containsMatchIn(name)) return false
        val minDur = if (preset == MoodPreset.VEDIC_MANTRAS) 120_000L else 85_000L
        if (durationMs < minDur) return false
        val maxDur = when {
            preset == MoodPreset.VEDIC_MANTRAS -> 12L * 60_000L
            allowLongPieces -> 38L * 60_000L
            else -> 12L * 60_000L
        }
        if (durationMs > maxDur) return false
        return true
    }

    /** BeatWall v31.0 — Universal 365-Day Never-Play Shield across EVERY mood, radio, pivot, search & cache. */
    fun isGloballyCleanTrack(
        trackName: String,
        artistName: String,
        albumName: String,
        preset: MoodPreset? = null
    ): Boolean {
        val hay = "$trackName $artistName $albumName"
        if (GENERAL_JUNK_BLOCK_REGEX.containsMatchIn(hay)) return false
        if (UNIVERSAL_FOREIGN_SCRIPT_REGEX.containsMatchIn(hay)) return false
        if (HOLIDAY_REGEX.containsMatchIn(hay)) return false
        if (SACRED_EXCLUDED_REGEX.containsMatchIn(hay)) return false
        if (FOREIGN_NON_EN_IN_BLOCK_REGEX.containsMatchIn(hay)) return false
        if (preset == MoodPreset.CLASSICAL && CLASSICAL_CHURCH_VOCAL_BLOCK_REGEX.containsMatchIn(hay)) return false
        return true
    }

    private val SACRED_EXCLUDED_REGEX = Regex(
        """\b(shabad|gurbani|gurudwara|waheguru|satnam|khalsa|hazuri\s*ragi|ragi|bhai\s+\w+\s+singh|japji|rehras|sukhmani|gospel|hymn|hymns|jesus|yeshu|yesu|masih|maseeh|christ|christian|catholic|evangelical|church|cathedral|chapel|pastor|bishop|worship|hillsong|bethel|maverick\s*city|chris\s*tomlin|lauren\s*daigle|casting\s*crowns|mercyme|pentatonix|michael\s*bubl|mariah\s*carey|hallelujah|alleluia|hosanna|amen|praise\s+the\s+lord|holy\s+spirit|holy\s+father|lord'?s\s+prayer|bible|psalm|psalms|yahweh|jehovah|messiah|savior|saviour|crucifix|calvary|galilee|nazareth|bethlehem|manger|nativity|emmanuel|immanuel|virgin\s+mary|mother\s+mary|christmas|krishmas|xmas|carol|carols|noel|santa|jingle|silent\s+night|holy\s+night|joy\s+to\s+the\s+world|o\s+come\s+all\s+ye|away\s+in\s+a\s+manger|hark\s+the\s+herald|little\s+drummer|deck\s+the\s+halls|we\s+wish\s+you|feliz\s+navidad|merry\s+christmas|yuletide|mistletoe|reindeer|snowman|sleigh|advent|church\s*choir|gospel\s*choir|cathedral\s*choir|boys\s*choir|christmas\s*choir|liturgical\s*choir|nasheed|naat|qawwali|hamd|allah|ramadan|eid|sufi|ghazal|dj\s+remix|club\s+mix|party\s+mix)\b""",
        RegexOption.IGNORE_CASE
    )

    /** BeatWall v31.4 — Field-separated devotional/raga grounding checked ONLY on Track Title + Album Name (never artist surnames like Udit Narayan or Devi Sri Prasad). Includes rich Odia temple vocabulary. */
    private val SACRED_TITLE_ALBUM_REGEX = Regex(
        """\b(bhajan|bhajans|aarti|arti|stotram|stotra|ashtakam|ashtak|chalisa|mantra|mantras|stuti|kirtan|bhakti|devotional|prarthana|prabhati|suprabhatam|sahasranamam|sahasranama|atharvashirsha|keerthanalu|jagannath|jagannatha|kalia|srikhetra|neelachala|nilachala|nila\s*shaila|chaka\s*akhi|chaka\s*nayana|rathayatra|ratha\s*yatra|singhadwara|singhaduar|bada\s*deula|bada\s*danda|patitapabana|daitari|dinabandhu|manima|pahandi|gundicha|janana|tarini|samaleswari|mangala|tulasi|shiv|shiva|rudra|mahakal|mahadev|bholenath|shankar|shankara|tandav|bhairav|ganesh|ganesha|ganpati|ganapati|gajanana|vinayaka|hanuman|bajrang|sankat\s*mochan|ram|rama|siya|raghupati|ayodhya|krishna|govind|govinda|gopala|radha|radhe|kanha|achyutam|keshavam|vishnu|narayan|narayana|narasimha|venkateswara|balaji|durga|kali|devi|aigiri|mahishasura|bhavani|amba|maa|saraswati|lakshmi|laxmi|sai|gayatri|om\s+namah|namo\s+namo|deva\s+shree|raag|raga|bansuri|sitar|santoor|odissi)\b""",
        RegexOption.IGNORE_CASE
    )

    /** BeatWall v31.4 — Pure devotional / morning-raga artists ONLY (dual-genre singers like Namita Agrawal, Anuradha Paudwal, Suresh Wadkar, Hariharan, Humane Sagar, Jubin Nautiyal must match SACRED_TITLE_ALBUM_REGEX on the specific track/album). */
    private val PURE_DEVOTIONAL_ARTIST_REGEX = Regex(
        """\b(bhikari\s*bal|arabinda\s*muduli|braj\s*mohan|uma\s*mohan|subbulakshmi|agam\s*aggarwal|manoj\s*soni|samarpit|hansraj\s*raghuwanshi|narci|sounds\s*of\s*isha|hariprasad\s*chaurasia|shivkumar\s*sharma|jaya\s*kishori|indresh\s*upadhyay|rasraj\s*ji|madhavas|swasti\s*mehul|rishab\s*rikhiram)\b""",
        RegexOption.IGNORE_CASE
    )

    /** Exclusion-based Sacred filter: allows any Odia, Hindi, Sanskrit, or Telugu devotional artist/deity while filtering out off-genre or non-matching traditions. */
    fun isSacredTrackAllowed(trackName: String, artistName: String, albumName: String): Boolean {
        val hay = "$trackName $artistName $albumName"
        return !SACRED_EXCLUDED_REGEX.containsMatchIn(hay)
    }

    /** BeatWall v31.4 — Field-separated Morning Sacred verifier (4:30–10:30 AM): proves devotion on Title/Album (never surname) OR pure devotional legend, eliminating dual-genre romantic album leaks. */
    fun isMorningSacredVerified(trackName: String, artistName: String, albumName: String): Boolean {
        if (!isSacredTrackAllowed(trackName, artistName, albumName)) return false
        val titleAlbum = "$trackName $albumName"
        return SACRED_TITLE_ALBUM_REGEX.containsMatchIn(titleAlbum) ||
            VEDIC_POSITIVE_REGEX.containsMatchIn(titleAlbum) ||
            PURE_DEVOTIONAL_ARTIST_REGEX.containsMatchIn(artistName)
    }

    private val CLASSICAL_RAGA_BLOCK_REGEX = Regex(
        """\b(raga|raag|raaga|alaap|alap|sitar|santoor|bansuri|sarod|tabla|veena|shehnai|hindustani|carnatic|teen\s*taal|teentaal|ek\s*taal|gat\s+in|dhun|khayal|khyal|thumri|hariprasad\s*chaurasia|zakir\s*hussain|amjad\s*ali\s*khan|shivkumar\s*sharma|ravi\s*shankar|l\.?\s*subramaniam|ronu\s*majumdar|nikhil\s*banerjee|shahid\s*parvez|satish\s*vyas|bismillah\s*khan|bhimsen\s*joshi|rashid\s*khan|g\.?s\.?\s*sachdev|punya\s*srinivas|tilak\s*kamod|malkauns|yaman|bhairavi|darbari|hamsadhwani|kafi|marwa)\b""",
        RegexOption.IGNORE_CASE
    )

    private val ENERGETIC_BLOCK_REGEX = Regex(
        """\b(acoustic|unplugged|lofi|lo-fi|slow|slowed|reprise|piano|lullaby|sad|ambient|sleep|meditation|instrumental|ballad|soft|chill|calm|bhajan|mantra|stotram|aarti|chalisa|maa\s*durga|christmas|jingle\s*bell|agam\s*agba)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SAMBALPURI_VALID_REGEX = Regex(
        """(sambalpuri|rangabati|sefali|dalkhai|rasarkeli|rasar\s*keli|chumki|rasia|mantu\s*chhuria|umakanta|jitendra\s*haripal|shantanu\s*sahu|rukshana|nil\s*sagar|archana\s*padhi|krishna\s*patel|aseema\s*panda|humane\s*sagar|human\s*sagar|kuldeep\s*pattanaik|odia|odisha|kalahandi|bolangir|bargarh|sonepur|baja|nua\s*khai|nuakhai|jhula|bairi|tor\s+|mor\s+|mui\s+|tui\s+)""",
        RegexOption.IGNORE_CASE
    )

    private val BOLLYWOOD_HINDI_LEAK_REGEX = Regex(
        """\b(arijit\s*singh|pritam|vishal[- ]shekhar|vishal\s*dadlani|shekhar\s*ravjiani|neha\s*kakkar|tony\s*kakkar|sukhwinder\s*singh|sonu\s*nigam|udit\s*narayan|alka\s*yagnik|jatin[- ]lalit|salim[- ]sulaiman|salim\s*merchant|kailash\s*kher|mithoon|ajay[- ]atul|badshah|mohit\s*chauhan|atif\s*aslam|himesh|rahat\s*fateh|dj\s*chetas|aastha\s*gill|sachin[- ]jigar|sadhana\s*sargam|abhijeet|mustafa\s*zahid|tanishk\s*bagchi|jubin\s*nautiyal|armaan\s*malik|bollywood|hindi|ek\s*villain|dostana|chennai\s*express|simmba|satyameva|luka\s*chuppi|khakee|kabhi\s*khushi|fanaa|main\s*hoon\s*na|barfi|tere\s*naam|chalte\s*chalte)\b""",
        RegexOption.IGNORE_CASE
    )

    private val ODIA_POSITIVE_REGEX = Regex(
        """(odia|oriya|odisha|babushaan|anubhav\s*mohanty|sabyasachi|sundargarh|daman|sister\s*sridevi|local\s*toka|love\s*station|romeo\s*the\s*lover|amar\s*gaan|humane\s*sagar|human\s*sagar|ira\s*mohanty|tapu\s*mishra|bibhu\s*kishore|swayam\s*padhi|kuldeep\s*pattanaik|diptirekha|ananya\s*sritam|aseema\s*panda|satyajeet\s*pradhan|kumar\s*bapi|t\.?\s*souri|namita\s*agrawal|subash\s*dash|gita\s*dash|tansen\s*singh|sailabhama|akshaya\s*mohanty|prafulla\s*kar|goodly\s*rath|prem\s*anand|abhijit\s*majumdar|malay\s*mishra|baidyanath\s*dash|gourav\s*anand|bijay\s*anand|amar\s*dash|achurjya|mantu\s*chhuria|umakanta|nil\s*sagar|archana\s*padhi|antaras|sefali|kuili|alta\s*makhi|malmali|rasia|monika|prema|tuma|tume|mote|mate|mo\s+mana|tu\s+mo|mun\s+to|e\s+mana|heichi|heijae|sambalpuri)""",
        RegexOption.IGNORE_CASE
    )

    private val SOUTH_POSITIVE_REGEX = Regex(
        """(telugu|tamil|malayalam|kannada|tollywood|kollywood|mollywood|sandalwood|allu\s*arjun|prabhas|vijay|rajinikanth|mahesh\s*babu|anirudh|devi\s*sri\s*prasad|thaman|keeravani|ravi\s*basrur|santhosh\s*narayanan|sid\s*sriram|yuvan\s*shankar|harris\s*jayaraj|mani\s*sharma|vishal\s*chandrashekhar|mickey\s*j\s*meyer|mangli|ram\s*miriyala|penchal\s*das|rahul\s*sipligunj|g\.?v\.?\s*prakash|sushin\s*shyam|hesham|ilaiyaraaja|raghava\s*lawrence|praveen\s*lakaraju|kala\s*bhairava|s\.?p\.?\s*balasubrahmanyam|chitra|harish\s*raghavendra|devara|leo|jailer|vikram|petta|master|mersal|theri|kaththi|beast|kgf|salaar|kalki|pushpa|rrr|baahubali|ala\s*vaikunthapurramuloo|sita\s*ramam|hi\s*nanna|arjun\s*reddy|geetha\s*govindam|rangasthalam|arya\s*2|mirchi|vaathi|naatu|marana\s*mass|chuttamalle|ayudha\s*pooja|inthandanga|guruvaram|yegiri)""",
        RegexOption.IGNORE_CASE
    )

    private val LOUD_REMIX_BLOCK_REGEX = Regex(
        """\b(dj|remix|club\s*mix|party\s*mix|mashup|medley|megamix|edm|bass\s*boosted|hardstyle|dubstep|phonk|trap\s*mix|item\s*song|heavy\s*metal|agam\s*agba)\b""",
        RegexOption.IGNORE_CASE
    )

    private val MASHUP_POSITIVE_REGEX = Regex(
        """\b(mashup|medley|megamix|non[- ]?stop|dj\s*chetas|kiran\s*kamath|dj\s*nyk|dj\s*lijo|dj\s*angel|dj\s*shadow|dj\s*notorious)\b""",
        RegexOption.IGNORE_CASE
    )

    private val NON_ENGLISH_BLOCK_REGEX = Regex(
        """\b(bhajan|stotram|chalisa|aarti|sambalpuri|odia|bollywood|hindi|telugu|tamil|bhojpuri|punjabi|haryanvi|marathi|garba|dandiya|pachtaoge|lagan\s*lagi|kaffara|pee\s*loon|kamariya|arijit|pritam|neha\s*kakkar|tony\s*kakkar|sukhwinder|dj\s*chetas|mohit\s*chauhan|aastha\s*gill|sachin|jigar|badshah|shreya\s*ghoshal|sonu\s*nigam|atif\s*aslam|vishal|shekhar|kailash\s*kher|jubin|armaan\s*malik|agam\s*agba)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SOOTHING_BLOCK_REGEX = Regex(
        """\b(gladiator|devotional|bhajan|mantra|stotram|aarti|chalisa|vocal|feat\.|ft\.|lyrics|remix|dj|mashup|medley|rock|rap|hip\s*hop|bollywood)\b""",
        RegexOption.IGNORE_CASE
    )

    private val HINDI_INSTRUMENTAL_BLOCK_REGEX = Regex(
        """\b(flute\s*version|unwind\s*instrumental|instrumental\s*version|instrumental|karaoke|piano\s*version|box\s*of\s*music)\b""",
        RegexOption.IGNORE_CASE
    )

    private val UNPLUGGED_DEVOTIONAL_BLOCK_REGEX = Regex(
        """\b(namami\s*shambhu|shiv\s*shambhu|religious\s*india|bhajan|stotram|aarti|chalisa|mantra)\b""",
        RegexOption.IGNORE_CASE
    )

    private val GOLD2000S_STRAY_BLOCK_REGEX = Regex(
        """\b(the\s*weeknd|billie\s*eilish|taylor\s*swift|sabrina\s*carpenter|jennie|kurumozhiyude|malayalam)\b""",
        RegexOption.IGNORE_CASE
    )

    private val FOREIGN_NON_EN_IN_BLOCK_REGEX = Regex(
        """\b(sehnsucht|santiano|schlager|deutsch|k-pop|kpop|j-pop|jpop|c-pop|mandopop|cantopop|arabesk|turkish\s*pop|turkish\s*trap|arabic\s*pop|russian\s*pop)\b""",
        RegexOption.IGNORE_CASE
    )

    private val GENERAL_JUNK_BLOCK_REGEX = Regex(
        """\b(lofi\s*flip|nightcore|sped\s*up|slowed\s*\+?\s*reverb|gym\s*phonk|agam\s*agba)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SHAKTI_POWER_SIGNATURE_REGEX = Regex(
        """\b(rudra\s*bhasma|manoj\s*soni|agam\s*aggarwal|samarpit|aigiri\s*nandini|rudrashtakam|shiv\s*tandav|tandav|kaal\s*bhairav|jai\s*kal\s*mahakal|aasman\s*ko\s*chukar|mahishasura|hansraj\s*raghuwanshi|narci|nikhar\s*juneja|rock|metal|rap|aarambh)\b""",
        RegexOption.IGNORE_CASE
    )

    /** BeatWall v31.4 — Field-separated Shakti grounding: deity/stotram words checked on Title/Album only, pure power-bhakti artists checked on Artist. */
    private val SHAKTI_TITLE_ALBUM_REGEX = Regex(
        """\b(shiv|shiva|rudra|mahakal|mahadev|bholenath|shankar|shankara|tandav|bhairav|ganesh|ganesha|ganpati|gajanana|mourya|hanuman|bajrang|sankat\s*mochan|maruti|narasimha|ugram\s*veeram|vishnu|narayan|narayana|krishna|govind|mahabharat|ram|rama|siya|raghupati|ayodhya|devi|durga|kali|aigiri|mahishasura|bhavani|amba|stotram|stotra|ashtakam|chalisa|mantra|stuti|bhasma|aarambh\s*hai\s*prachand|namo\s*namo|samaleswari|tarini|jagannath)\b""",
        RegexOption.IGNORE_CASE
    )
    private val SHAKTI_PURE_ARTIST_REGEX = Regex(
        """\b(agam\s*aggarwal|manoj\s*soni|samarpit|hansraj\s*raghuwanshi|narci|nikhar\s*juneja|sounds\s*of\s*isha)\b""",
        RegexOption.IGNORE_CASE
    )
    private fun isShaktiGrounded(trackName: String, artistName: String, albumName: String): Boolean {
        return SHAKTI_TITLE_ALBUM_REGEX.containsMatchIn("$trackName $albumName") ||
            SHAKTI_PURE_ARTIST_REGEX.containsMatchIn(artistName)
    }

    private val ODIA_BHAJAN_BLOCK_REGEX = Regex(
        """\b(bhajan|aarti|stotram|chalisa|stuti|kirtan|bhakti|jagannath|kalia|tarini|samaleswari|rathayatra|singhadwara|bada\s*deula|janana|bhikari\s*bal|arabinda\s*muduli|braj\s*mohan)\b""",
        RegexOption.IGNORE_CASE
    )

    // BeatWall v31.8.1 — Pure Ancient Vedic Mantras Hard Anti-Spa (track title only so SEO album names pass!), Anti-Film/Pop (full metadata), Positive Sanskrit Gate & Fierce Opener Detector
    private val VEDIC_TITLE_SLOP_REGEX = Regex(
        """\b(108\s*times|108\s*repetitions|432\s*hz|528\s*hz|963\s*hz|chakra|healing|sleep|meditation|relaxing|lofi|lo-fi|slowed|reverb|trance|chillout|chill\s*out|ambient|spa|yoga|study\s*music|dj\s*remix|club\s*mix|rap|hip\s*hop|pop\s*bhajan)\b""",
        RegexOption.IGNORE_CASE
    )
    private val VEDIC_FILM_BHAKTI_BLOCK_REGEX = Regex(
        """\b(bollywood|filmi|film\s*song|movie\s*song|odia\s*bhajan|bhikari\s*bal|arabinda\s*muduli|namita\s*agrawal|anuradha\s*paudwal|suresh\s*wadkar|jubin\s*nautiyal|hansraj\s*raghuwanshi|sachet\s*parampara|b\s*praak|arijit|shreya\s*ghoshal|lata\s*mangeshkar|kishore\s*kumar|kumar\s*sanu|udit\s*narayan)\b""",
        RegexOption.IGNORE_CASE
    )
    private val VEDIC_POSITIVE_REGEX = Regex(
        """\b(stotram|stotra|ashtakam|suktam|sukta|rudram|namakam|chamakam|mantra|shloka|sloka|kavacham|kavacha|sahasranama|atharvashirsha|tandav|tandava|dhyanam|dhyan|shatakam|mahamrityunjaya|gayatri|aigiri\s*nandini|mahishasura\s*mardini|kalabhairava|kaal\s*bhairav|bhairav|rudrashtakam|ugram\s*veeram|narasimha|aditya\s*hridayam|aditya\s*hridaya|argala|nirvana\s*shatakam|lingashtakam|bilvashtakam|purusha|narayana\s*suktam|mantra\s*pushpam|vedic|veda|sanskrit|om\s*dim|dimbita|damaru|sadashiva|shiva\s*dhyan|chidananda|shivoham)\b""",
        RegexOption.IGNORE_CASE
    )
    private val VEDIC_SUKTA_BUCKET_REGEX = Regex(
        """\b(suktam|sukta|rudram|namakam|chamakam|mantra\s*pushpam|purusha|narayana\s*suktam|durga\s*suktam|mahamrityunjaya|atharvashirsha|sahasranama|vedic\s*chant)\b""",
        RegexOption.IGNORE_CASE
    )
    private val VEDIC_FIERCE_OPENER_REGEX = Regex(
        """\b(om\s*dim|dimbita|damaru|sadashiva\s*dhyan|shiva\s*dhyan|shiv\s*tandav|tandav\s*stotram|kalabhairava|kaal\s*bhairav|batuk\s*bhairav|rudrashtakam|ugram\s*veeram|narasimha\s*kavacham|mahishasura\s*mardini|aigiri\s*nandini|argala\s*stotram|aditya\s*hridaya|nirvana\s*shatakam)\b""",
        RegexOption.IGNORE_CASE
    )
    fun isVedicTrackClean(trackName: String, artistName: String, albumName: String): Boolean {
        val hay = "$trackName $artistName $albumName"
        return isSacredTrackAllowed(trackName, artistName, albumName) &&
            !VEDIC_TITLE_SLOP_REGEX.containsMatchIn(trackName) &&
            !VEDIC_FILM_BHAKTI_BLOCK_REGEX.containsMatchIn(hay) &&
            VEDIC_POSITIVE_REGEX.containsMatchIn(hay)
    }
    fun isFierceVedicStotram(trackName: String, artistName: String, albumName: String): Boolean {
        return isVedicTrackClean(trackName, artistName, albumName) &&
            VEDIC_FIERCE_OPENER_REGEX.containsMatchIn("$trackName $albumName")
    }

    private val SERENE_TEMPLE_SIGNATURE_REGEX = Regex(
        """\b(bhikari\s*bal|namita\s*agrawal|arabinda\s*muduli|anuradha\s*paudwal|suresh\s*wadkar|lullaby|sleep\s*mantra)\b""",
        RegexOption.IGNORE_CASE
    )

    /** BeatWall v31.0 — Universal 365-Day Shield + Living Discovery Purity Gate across all 15 moods. */
    fun isTrackAllowedForPreset(
        preset: MoodPreset,
        trackName: String,
        artistName: String,
        albumName: String,
        window: CircadianWindow? = null,
        fromVerifiedSource: Boolean = false,
        microSlot: MicroSlot? = null,
        isCar: Boolean = false,
        isRain: Boolean = false
    ): Boolean {
        val hay = "$trackName $artistName $albumName"
        if (!isGloballyCleanTrack(trackName, artistName, albumName, preset)) return false
        if (preset == MoodPreset.AUTO_PILOT &&
            (window == CircadianWindow.DAWN_WAKEUP || window == CircadianWindow.MORNING_FOCUS)
        ) {
            if (!isMorningSacredVerified(trackName, artistName, albumName)) return false
            if (microSlot == MicroSlot.MORNING_SHAKTI_8AM && isCar) {
                if (SERENE_TEMPLE_SIGNATURE_REGEX.containsMatchIn(hay) || VEDIC_TITLE_SLOP_REGEX.containsMatchIn(trackName)) return false
            }
            return true
        }
        return when (preset) {
            MoodPreset.SACRED -> isMorningSacredVerified(trackName, artistName, albumName) && !SHAKTI_POWER_SIGNATURE_REGEX.containsMatchIn(hay)
            MoodPreset.SHAKTI_TANDAV -> isSacredTrackAllowed(trackName, artistName, albumName) && !SERENE_TEMPLE_SIGNATURE_REGEX.containsMatchIn(hay) && isShaktiGrounded(trackName, artistName, albumName)
            MoodPreset.VEDIC_MANTRAS -> isVedicTrackClean(trackName, artistName, albumName)
            MoodPreset.ENERGETIC -> !ENERGETIC_BLOCK_REGEX.containsMatchIn(hay) && !CLASSICAL_RAGA_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.DJ_EDM -> !ENERGETIC_BLOCK_REGEX.containsMatchIn(hay) && !CLASSICAL_RAGA_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.SAMBALPURI -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !BOLLYWOOD_HINDI_LEAK_REGEX.containsMatchIn(hay) && (fromVerifiedSource || SAMBALPURI_VALID_REGEX.containsMatchIn(hay))
            MoodPreset.CLASSICAL -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.SOOTHING -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !CLASSICAL_RAGA_BLOCK_REGEX.containsMatchIn(hay) && !SOOTHING_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.UNPLUGGED -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !UNPLUGGED_DEVOTIONAL_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.ENGLISH -> !NON_ENGLISH_BLOCK_REGEX.containsMatchIn(hay) && !BOLLYWOOD_HINDI_LEAK_REGEX.containsMatchIn(hay)
            MoodPreset.ODIA -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !ODIA_BHAJAN_BLOCK_REGEX.containsMatchIn(hay) && !BOLLYWOOD_HINDI_LEAK_REGEX.containsMatchIn(hay) && (fromVerifiedSource || ODIA_POSITIVE_REGEX.containsMatchIn(hay))
            MoodPreset.SOUTH_FOLK -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !BOLLYWOOD_HINDI_LEAK_REGEX.containsMatchIn(hay) && (fromVerifiedSource || SOUTH_POSITIVE_REGEX.containsMatchIn(hay))
            MoodPreset.HINDI -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !HINDI_INSTRUMENTAL_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.GOLD_2000S -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !GOLD2000S_STRAY_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.MONSOON_DRIVE -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.MASHUPS -> MASHUP_POSITIVE_REGEX.containsMatchIn(hay) && !CLASSICAL_RAGA_BLOCK_REGEX.containsMatchIn(hay)
            MoodPreset.AUTO_PILOT -> when {
                // BeatWall v31.7.12: BeatFlow inherits strict slot-specific purity gates!
                microSlot == MicroSlot.EVENING_SAMBALPURI_5PM && !isRain ->
                    !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) &&
                        !BOLLYWOOD_HINDI_LEAK_REGEX.containsMatchIn(hay) &&
                        !ODIA_BHAJAN_BLOCK_REGEX.containsMatchIn(hay) &&
                        !UNPLUGGED_DEVOTIONAL_BLOCK_REGEX.containsMatchIn(hay) &&
                        (fromVerifiedSource || SAMBALPURI_VALID_REGEX.containsMatchIn(hay) || ODIA_POSITIVE_REGEX.containsMatchIn(hay))
                microSlot == MicroSlot.POST_DINNER_UNPLUGGED ->
                    !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !UNPLUGGED_DEVOTIONAL_BLOCK_REGEX.containsMatchIn(hay)
                !isCar && (microSlot == MicroSlot.DEEP_NIGHT_SLEEP || microSlot == MicroSlot.LATE_EVENING_CALM) ->
                    !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay) && !CLASSICAL_RAGA_BLOCK_REGEX.containsMatchIn(hay) && !SOOTHING_BLOCK_REGEX.containsMatchIn(hay)
                else -> !LOUD_REMIX_BLOCK_REGEX.containsMatchIn(hay)
            }
        }
    }

    /** BeatWall v28.6 + v31.7.12 — Preset & BeatFlow-Slot Playlist-Title Relevance Gate. */
    fun isPlaylistTitleRelevantForPreset(
        preset: MoodPreset,
        playlistTitle: String,
        isMorningSacred: Boolean = false,
        microSlot: MicroSlot? = null,
        isRain: Boolean = false
    ): Boolean {
        val low = playlistTitle.lowercase(Locale.US)
        if (SACRED_EXCLUDED_REGEX.containsMatchIn(low) || HOLIDAY_REGEX.containsMatchIn(low) ||
            UNIVERSAL_FOREIGN_SCRIPT_REGEX.containsMatchIn(playlistTitle) ||
            FOREIGN_NON_EN_IN_BLOCK_REGEX.containsMatchIn(low)
        ) return false
        if (preset == MoodPreset.VEDIC_MANTRAS) {
            return VEDIC_POSITIVE_REGEX.containsMatchIn(low) &&
                !VEDIC_TITLE_SLOP_REGEX.containsMatchIn(low) &&
                !VEDIC_FILM_BHAKTI_BLOCK_REGEX.containsMatchIn(low)
        }
        if (preset == MoodPreset.SACRED || preset == MoodPreset.SHAKTI_TANDAV || (preset == MoodPreset.AUTO_PILOT && isMorningSacred)) {
            return Regex("""\b(bhajan|bhajans|bhakti|devotional|aarti|arti|stotram|stotra|mantra|chalisa|jagannath|rathayatra|tarini|samaleswari|shiv|shiva|mahadev|mahakal|hanuman|ganesh|ganpati|krishna|ram|vishnu|durga|devi|hindu|prabhati|sanskrit|suprabhatam|raga|raag|tandav|rudra|agam|bhikari|arabinda|shakti)\b""").containsMatchIn(low)
        }
        return when (preset) {
            MoodPreset.ODIA -> Regex("""(odia|oriya|odisha|babushaan|anubhav|sabyasachi|humane|akshaya|aseema|kuldeep|swayam|sambalpuri)""").containsMatchIn(low) &&
                !Regex("""(bollywood|hindi|punjabi)""").containsMatchIn(low)
            MoodPreset.SAMBALPURI -> Regex("""(sambalpuri|western\s*odisha|odia|mantu|umakanta|rangabati|dalkhai)""").containsMatchIn(low) &&
                !Regex("""(bollywood|hindi|punjabi)""").containsMatchIn(low)
            MoodPreset.SOUTH_FOLK -> Regex("""(telugu|tamil|tollywood|kollywood|south|malayalam|kannada|anirudh|dsp|thaman)""").containsMatchIn(low) &&
                !Regex("""(bollywood|hindi)""").containsMatchIn(low)
            MoodPreset.ENGLISH -> !Regex("""(hindi|bollywood|desi|punjabi|indian|odia|tamil|telugu|bhojpuri)""").containsMatchIn(low)
            MoodPreset.DJ_EDM -> Regex("""(dj|remix|edm|bass|party|club|dance|bhangra|house|trance|mashup)""").containsMatchIn(low) &&
                !Regex("""(classical|raga|raag|bhajan|mantra|devotional|sleep|calm)""").containsMatchIn(low)
            MoodPreset.ENERGETIC -> !Regex("""(classical|raga|raag|bhajan|mantra|sleep|calm|lofi|sad|acoustic|christmas)""").containsMatchIn(low)
            MoodPreset.SOOTHING -> Regex("""(sleep|calm|rain|ocean|sea|forest|nature|bird|ambient|piano|peaceful|relax|meditation|zen|soothing|instrumental)""").containsMatchIn(low) &&
                !Regex("""(raga|raag|classical|hindustani|carnatic|bollywood|hindi|devotional|bhajan)""").containsMatchIn(low)
            MoodPreset.MASHUPS -> Regex("""(mashup|medley|megamix|chetas|kiran\s*kamath|dj\s*nyk|non[- ]?stop)""").containsMatchIn(low)
            MoodPreset.AUTO_PILOT -> when {
                microSlot == MicroSlot.EVENING_SAMBALPURI_5PM && !isRain ->
                    Regex("""(sambalpuri|western\s*odisha|odia|mantu|umakanta|rangabati|dalkhai)""").containsMatchIn(low) &&
                        !Regex("""(bollywood|hindi|punjabi|bhajan|devotional)""").containsMatchIn(low)
                else -> true
            }
            else -> true
        }
    }

    // BeatWall v31.0 — Universal 365-Day Spotify Artist Genre Shield (blocks Christian/Islamic/Sikh/Turkish/Arabic/K-Pop/J-Pop/Russian globally; keeps Classical & Spanish/Latin safe!)
    private val GENRE_GLOBAL_NEVER_PLAY = Regex(
        """(christian|gospel|worship|ccm|christmas|holiday|carol|church\s*choir|gospel\s*choir|cathedral|praise|nasheed|qawwali|sufi|ghazal|gurbani|shabad|turkish\s*(pop|trap|hip\s*hop|rap|rock|folk)|arabesk|arabic\s*(pop|hip\s*hop|rap)|persian\s*pop|russian\s*(pop|rap|hip\s*hop)|k-pop|j-pop|c-pop|mandopop|cantopop|schlager|thai\s*pop)""",
        RegexOption.IGNORE_CASE
    )
    private val GENRE_INDIAN_WHITELIST = Regex(
        """(indian|hindi|bollywood|filmi|desi|bhajan|hindu|mantra|odia|oriya|sambalpuri|bengali|marathi|punjabi|gujarati|tamil|telugu|malayalam|kannada|tollywood|kollywood|mollywood|sandalwood|carnatic|hindustani|classical|raga|folk|bhangra|indipop)""",
        RegexOption.IGNORE_CASE
    )
    private val GENRE_WESTERN_ROCK_POP_BLOCK = Regex(
        """(classic rock|hard rock|glam rock|album rock|punk|heavy metal|death metal|thrash|country|k-pop|j-pop|hip hop|gangster rap|trap|drill|edm|dubstep|house|techno)""",
        RegexOption.IGNORE_CASE
    )

    fun isArtistGenreGloballyAllowed(artistGenres: Set<String>): Boolean {
        if (artistGenres.isEmpty()) return true
        return !GENRE_GLOBAL_NEVER_PLAY.containsMatchIn(artistGenres.joinToString(" | "))
    }
    private val GENRE_LOUD_BLOCK = Regex(
        """(heavy metal|death metal|black metal|hardstyle|dubstep|phonk|drill|trap|edm|electro house|big room|rave|punk)""",
        RegexOption.IGNORE_CASE
    )
    private val GENRE_NON_ENGLISH_BLOCK = Regex(
        """(filmi|bollywood|tollywood|kollywood|mollywood|sandalwood|bhajan|devotional|odia|oriya|sambalpuri|bhojpuri|haryanvi|punjabi|marathi|gujarati|bengali|carnatic|hindustani)""",
        RegexOption.IGNORE_CASE
    )
    private val GENRE_SACRED_EXCLUDE = Regex(
        """(christian|gospel|worship|ccm|christmas|holiday|carol|church\s*choir|gospel\s*choir|cathedral|praise|nasheed|qawwali|sufi|ghazal|gurbani)""",
        RegexOption.IGNORE_CASE
    )
    private val GENRE_ODIA_POS = Regex("""(odia|oriya|sambalpuri)""", RegexOption.IGNORE_CASE)
    private val GENRE_ODIA_BOLLY = Regex("""(bollywood|filmi|hindi|punjabi|desi\s*pop)""", RegexOption.IGNORE_CASE)
    private val GENRE_SOUTH_POS = Regex("""(tamil|telugu|tollywood|kollywood|malayalam|kannada|mollywood|sandalwood|carnatic)""", RegexOption.IGNORE_CASE)
    private val GENRE_SOUTH_BOLLY = Regex("""(bollywood|filmi|hindi|punjabi)""", RegexOption.IGNORE_CASE)
    private val GENRE_ENERGETIC_EXCLUDE = Regex("""(hindustani|carnatic|indian\s*classical|raga|bhajan|devotional|mantra|sleep|ambient)""", RegexOption.IGNORE_CASE)
    private val GENRE_SOOTHING_EXCLUDE = Regex("""(hindustani|carnatic|indian\s*classical|raga|bollywood|filmi|hip\s*hop|rap|metal)""", RegexOption.IGNORE_CASE)

    /** Uses real Spotify artist genres[] (batch-fetched via GET /v1/artists) to block genre leaks without penalizing untagged regional artists. */
    fun isArtistGenreAllowedForPreset(preset: MoodPreset, artistGenres: Set<String>): Boolean {
        if (artistGenres.isEmpty()) return true
        if (!isArtistGenreGloballyAllowed(artistGenres)) return false
        val joined = artistGenres.joinToString(" | ")
        val hasIndian = GENRE_INDIAN_WHITELIST.containsMatchIn(joined)
        return when (preset) {
            MoodPreset.VEDIC_MANTRAS -> {
                if (GENRE_SACRED_EXCLUDE.containsMatchIn(joined)) false
                else if (Regex("""(filmi|bollywood|ambient|sleep|lofi|trance|chillout|new\s*age)""", RegexOption.IGNORE_CASE).containsMatchIn(joined) && !Regex("""(mantra|vedic|sanskrit|hindu)""", RegexOption.IGNORE_CASE).containsMatchIn(joined)) false
                else if (GENRE_WESTERN_ROCK_POP_BLOCK.containsMatchIn(joined) && !hasIndian) false
                else true
            }
            MoodPreset.SHAKTI_TANDAV, MoodPreset.SACRED -> {
                if (GENRE_SACRED_EXCLUDE.containsMatchIn(joined)) false
                else if (GENRE_WESTERN_ROCK_POP_BLOCK.containsMatchIn(joined) && !hasIndian) false
                else true
            }
            MoodPreset.ODIA -> {
                val hasOdia = GENRE_ODIA_POS.containsMatchIn(joined)
                val isBollywood = GENRE_ODIA_BOLLY.containsMatchIn(joined)
                if (isBollywood && !hasOdia) false
                else if (GENRE_WESTERN_ROCK_POP_BLOCK.containsMatchIn(joined) && !hasIndian) false
                else true
            }
            MoodPreset.SOUTH_FOLK -> {
                val hasSouth = GENRE_SOUTH_POS.containsMatchIn(joined)
                val isBollywood = GENRE_SOUTH_BOLLY.containsMatchIn(joined)
                if (isBollywood && !hasSouth) false
                else if (GENRE_WESTERN_ROCK_POP_BLOCK.containsMatchIn(joined) && !hasIndian) false
                else true
            }
            MoodPreset.SAMBALPURI -> {
                if (GENRE_WESTERN_ROCK_POP_BLOCK.containsMatchIn(joined) && !hasIndian) false else true
            }
            MoodPreset.ENERGETIC, MoodPreset.DJ_EDM -> {
                !GENRE_ENERGETIC_EXCLUDE.containsMatchIn(joined)
            }
            MoodPreset.SOOTHING -> {
                !GENRE_LOUD_BLOCK.containsMatchIn(joined) && !GENRE_SOOTHING_EXCLUDE.containsMatchIn(joined)
            }
            MoodPreset.CLASSICAL, MoodPreset.UNPLUGGED -> {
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
            MoodPreset.VEDIC_MANTRAS -> if (VEDIC_SUKTA_BUCKET_REGEX.containsMatchIn(hay)) "vedic_sukta" else "fierce_stotram"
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
                BKT_ODIA.containsMatchIn(hay) -> "odia"
                Regex("""\b(bengali|bangla|fossils|rupam\s*islam|paglu|boshonto)\b""", RegexOption.IGNORE_CASE).containsMatchIn(hay) -> "bengali"
                Regex("""\b(punjabi|diljit|panjabi\s*mc|dhol|patola|mundian|imran\s*khan|karan\s*aujla|sidhu)\b""", RegexOption.IGNORE_CASE).containsMatchIn(hay) -> "punjabi"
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
        MoodPreset.VEDIC_MANTRAS -> maxOf(5, (targetCount * 70) / 100)
        MoodPreset.SHAKTI_TANDAV -> maxOf(4, (targetCount + 4) / 5)
        MoodPreset.SACRED -> maxOf(4, (targetCount + 4) / 5)
        MoodPreset.ENERGETIC -> maxOf(5, (targetCount * 28) / 100)
        MoodPreset.MONSOON_DRIVE -> maxOf(7, (targetCount * 42) / 100)
        else -> targetCount
    }

    /** BeatWall v28.5 — Structured Compound Search Plan for 4-Catalog Quick Search. */
    data class CustomSearchPlan(
        val rawQuery: String,
        val trackQueries: List<String>,
        val playlistQueries: List<String>,
        val albumQuery: String,
        val coreTokens: Set<String>,
        val moodTokens: Set<String>,
        val inferredPreset: MoodPreset?,
        val isSacredSearch: Boolean,
        val allowRemixes: Boolean,
        val ytMusicQuery: String
    )

    private val SEARCH_STOP_WORDS = setOf(
        "song", "songs", "music", "track", "tracks", "playlist", "playlists",
        "best", "top", "hit", "hits", "new", "latest", "old", "the", "of", "for", "and", "in", "my", "to", "a", "mix", "vibes", "vibe"
    )

    /** BeatWall v28.5 — Compound Intent Parser for multi-word Quick Search (e.g. "energetic ganesh", "sad odia", "Arijit Singh"). */
    fun buildCustomSearchPlan(rawQuery: String): CustomSearchPlan {
        val q = rawQuery.trim()
        val low = q.lowercase(Locale.US)
        val rawTokens = low.split(Regex("""[^a-z0-9]+""")).filter { it.length >= 2 }
        val nonStopTokens = rawTokens.filter { it !in SEARCH_STOP_WORDS }

        val isEnergeticMod = rawTokens.any { it in setOf("energetic", "energy", "power", "powerful", "fast", "rock", "tandav", "gym", "workout", "mass", "beats", "beat", "dhol", "upbeat", "hype", "high", "intense", "rage", "party", "dance") }
        val isRemixMod = rawTokens.any { it in setOf("dj", "remix", "edm", "bass", "mashup", "club", "trance", "party", "dance") }
        val isCalmMod = rawTokens.any { it in setOf("calm", "peaceful", "soothing", "soft", "slow", "relax", "meditation", "sleep", "lofi", "ambient", "quiet", "gentle", "serene") }
        val isSadMod = rawTokens.any { it in setOf("sad", "heartbreak", "emotional", "melancholy", "broken", "cry", "dard", "biraha") }
        val isRomanticMod = rawTokens.any { it in setOf("love", "romantic", "romance", "pyaar", "ishq", "prema") }
        val isUnpluggedMod = rawTokens.any { it in setOf("unplugged", "acoustic", "reprise", "stripped", "piano", "flute", "instrumental") }

        val hasVedic = rawTokens.any { it in setOf("vedic", "veda", "sanskrit", "suktam", "sukta", "rudram", "stotram", "ashtakam", "kalabhairava", "narasimha", "dimbita", "sadashiva") } || low.contains("om dim")
        val hasGanesh = rawTokens.any { it in setOf("ganesh", "ganesha", "ganpati", "bappa", "gajanana", "vinayak", "vighnaharta", "lambodara") }
        val hasShiv = rawTokens.any { it in setOf("shiv", "shiva", "mahadev", "bholenath", "shankar", "rudra", "mahakal", "bhole", "tandav") }
        val hasHanuman = rawTokens.any { it in setOf("hanuman", "bajrang", "bajrangbali", "mahabali", "sankatmochan", "maruti") }
        val hasRam = rawTokens.any { it in setOf("ram", "rama", "raghunandan", "ayodhya", "siya") }
        val hasKrishna = rawTokens.any { it in setOf("krishna", "kanha", "govinda", "madhava", "radha", "radhe", "gopala", "murlidhar") }
        val hasDevi = rawTokens.any { it in setOf("devi", "durga", "kali", "shakti", "mahishasura", "ambey", "mata", "bhavani", "chandika", "navratri", "garba") }
        val hasJagannath = rawTokens.any { it in setOf("jagannath", "kalia", "puri", "tarini", "nilachala") }
        val hasGenericSacred = rawTokens.any { it in setOf("bhajan", "mantra", "stotram", "stotra", "aarti", "arti", "chalisa", "kirtan", "bhakti", "devotional", "god", "temple", "sacred", "shloka", "sloka") }
        val isSacred = hasGanesh || hasShiv || hasHanuman || hasRam || hasKrishna || hasDevi || hasJagannath || hasGenericSacred

        val hasSambalpuri = rawTokens.any { it in setOf("sambalpuri", "rangabati", "dalkhai", "rasarkeli", "kalahandia") }
        val hasOdia = rawTokens.any { it in setOf("odia", "oriya", "odisha") }
        val hasTelugu = rawTokens.any { it in setOf("telugu", "tollywood") }
        val hasTamil = rawTokens.any { it in setOf("tamil", "kollywood") }
        val hasHindi = rawTokens.any { it in setOf("hindi", "bollywood") }
        val hasEnglish = rawTokens.any { it in setOf("english", "hollywood") }
        val hasClassical = rawTokens.any { it in setOf("classical", "raga", "raag", "sitar", "bansuri", "santoor", "carnatic", "hindustani", "odissi") }

        val moodTokens = HashSet<String>()
        if (isEnergeticMod) moodTokens.addAll(listOf("energetic", "power", "rock", "tandav", "dhol", "fast", "aarti", "anthem", "beats", "gym", "mass", "shakti", "high"))
        if (isRemixMod) moodTokens.addAll(listOf("dj", "remix", "edm", "bass", "dance", "party"))
        if (isCalmMod) moodTokens.addAll(listOf("calm", "peaceful", "soothing", "soft", "meditation", "mantra", "flute", "lofi", "ambient"))
        if (isSadMod) moodTokens.addAll(listOf("sad", "emotional", "dard", "heartbreak", "slow"))
        if (isRomanticMod) moodTokens.addAll(listOf("love", "romantic", "ishq", "pyaar", "melody"))
        if (isUnpluggedMod) moodTokens.addAll(listOf("unplugged", "acoustic", "reprise", "piano", "flute"))

        // 1. Deity-anchored compound searches (e.g. "energetic ganesh", "calm shiv", "ganesh", "hanuman workout")
        if (hasVedic && !isRemixMod && !isCalmMod) {
            val core = setOf("vedic", "sanskrit", "stotram", "ashtakam", "suktam", "rudram", "mantra", "tandav", "bhairav", "narasimha", "mahishasura", "dhyanam", "shloka")
            val tq = listOf(q, "Shiv Tandav Stotram Sanskrit", "Kalabhairava Ashtakam Sanskrit", "Rudrashtakam Sanskrit", "Sri Rudram Vedic chanting")
            val pq = listOf(q, "vedic mantras sanskrit chanting powerful", "ancient sanskrit stotram mantra")
            return CustomSearchPlan(q, tq, pq, "Vedic Mantras Sanskrit", core, moodTokens, MoodPreset.VEDIC_MANTRAS, true, false, q)
        }

        if (hasGanesh) {
            val core = setOf("ganesh", "ganesha", "ganpati", "bappa", "gajanana", "vinayak", "vighnaharta", "lambodara", "mangalmurti", "deva", "shendur", "sukh", "vakratunda", "atharvashirsha")
            val tq = if (isEnergeticMod || isRemixMod) listOf(
                "Deva Shree Ganesha",
                "Ganpati Bappa Morya energetic",
                "Mourya Re Shankar Mahadevan",
                "Ganesh rock power aarti dhol",
                "Agam Aggarwal Ganesh"
            ) else if (isCalmMod) listOf(
                "Ganesh Atharvashirsha peaceful",
                "Vakratunda Mahakaya mantra",
                "Ganesh calm meditation chant",
                "Shankar Mahadevan Ganesh"
            ) else listOf(
                "Ganesh stotram mantra",
                "Deva Shree Ganesha",
                "Shankar Mahadevan Ganesh",
                "Agam Aggarwal Ganesh",
                "Ganpati Bappa Morya"
            )
            val pq = if (isEnergeticMod || isRemixMod) listOf(
                "energetic ganesh songs",
                "Top 50 Ganpati Songs",
                "Ganpati Bappa energetic"
            ) else listOf(
                "$q playlist",
                "Ganesh Mantras Shlokas",
                "Ganpati Songs"
            )
            val preset = if (isEnergeticMod || isRemixMod) MoodPreset.SHAKTI_TANDAV else MoodPreset.SACRED
            return CustomSearchPlan(q, tq, pq, if (isEnergeticMod) "Ganpati Bappa energetic" else "Ganesh stotram", core, moodTokens, preset, true, isRemixMod, q)
        }

        if (hasShiv) {
            val core = setOf("shiv", "shiva", "mahadev", "bholenath", "shankar", "rudra", "mahakal", "bhole", "tandav", "namah", "har", "kailash", "damru", "neelkanth", "shambhu", "trishul", "nataraja")
            val tq = if (isEnergeticMod || isRemixMod) listOf(
                "Shiv Tandav Stotram rock",
                "Agam Aggarwal Shiva",
                "Narci Mahadev",
                "Hansraj Raghuwanshi Shiva",
                "Kailash Kher Shiva"
            ) else if (isCalmMod) listOf(
                "Om Namah Shivaya meditation",
                "Shiva peaceful mantra flute",
                "Karpura Gauram calm",
                "Shiva Dhyan mantra"
            ) else listOf(
                "Shiv Tandav Stotram",
                "Agam Aggarwal Shiva",
                "Kailash Kher Shiva",
                "Hansraj Raghuwanshi Shiva",
                "Nikhar Juneja Shiva"
            )
            val pq = if (isEnergeticMod) listOf("energetic shiv songs", "Mahadev energetic", "Shiv Tandav") else listOf(q, "Mahadev Shiva Songs", "Shiva Mantras")
            val preset = if (isEnergeticMod || isRemixMod) MoodPreset.SHAKTI_TANDAV else MoodPreset.SACRED
            return CustomSearchPlan(q, tq, pq, "Shiv Tandav Mahadev", core, moodTokens, preset, true, isRemixMod, q)
        }

        if (hasHanuman) {
            val core = setOf("hanuman", "bajrang", "bajrangbali", "mahabali", "sankatmochan", "maruti", "chalisa", "anjani", "ramdoot", "pawanputra", "maharudra")
            val tq = if (isEnergeticMod) listOf(
                "Mahabali Maharudra",
                "Aasman Ko Chukar Dekha",
                "Agam Aggarwal Hanuman",
                "Narci Hanuman",
                "Hanuman Chalisa rock"
            ) else listOf(
                "Hanuman Chalisa",
                "Agam Aggarwal Hanuman",
                "Sankatmochan Hanuman Ashtak",
                "Mahabali Maharudra"
            )
            val pq = listOf(q, "Hanuman energetic songs", "Bajrangbali songs")
            val preset = if (isEnergeticMod) MoodPreset.SHAKTI_TANDAV else MoodPreset.SACRED
            return CustomSearchPlan(q, tq, pq, "Hanuman Chalisa", core, moodTokens, preset, true, isRemixMod, q)
        }

        if (hasJagannath) {
            val core = setOf("jagannath", "kalia", "puri", "tarini", "nilachala", "patitapabana", "badadanda", "odia", "bhikari", "namita", "braj", "arabinda")
            val tq = listOf(
                "Braj Mohan Odia Jagannath bhajan",
                "Bhikari Bal Odia Jagannath bhajan",
                "Namita Agrawal Odia Jagannath bhajan",
                "Arabinda Muduli Jagannath bhajan",
                "Odia Jagannath bhakti geeta"
            )
            val pq = listOf("Odia Jagannath bhajan", "Jagannath songs Odia")
            return CustomSearchPlan(q, tq, pq, "Odia Jagannath bhajan", core, moodTokens, MoodPreset.SACRED, true, isRemixMod, q)
        }

        if (hasDevi || hasRam || hasKrishna || hasGenericSacred) {
            val deityWord = when {
                hasDevi -> "Durga Devi"
                hasRam -> "Shri Ram"
                hasKrishna -> "Krishna"
                else -> q
            }
            val core = HashSet<String>(nonStopTokens)
            if (hasDevi) core.addAll(listOf("devi", "durga", "kali", "shakti", "mahishasura", "mata", "bhavani", "ambey", "chandika", "navratri", "garba", "aigiri"))
            if (hasRam) core.addAll(listOf("ram", "rama", "raghunandan", "ayodhya", "siya", "ramayana", "janaki", "maryada"))
            if (hasKrishna) core.addAll(listOf("krishna", "kanha", "govinda", "madhava", "radha", "radhe", "gopala", "achyutam", "murlidhar"))
            if (hasGenericSacred) core.addAll(listOf("bhajan", "mantra", "stotram", "aarti", "chalisa", "kirtan", "bhakti", "shloka", "god"))
            val tq = if (isEnergeticMod) listOf(
                "$deityWord energetic power",
                "Agam Aggarwal $deityWord",
                "Narci $deityWord",
                "Aigiri Nandini rock",
                "$deityWord stotram powerful"
            ) else listOf(
                q,
                "$deityWord stotram mantra",
                "Agam Aggarwal $deityWord",
                "$deityWord bhajan modern"
            )
            val pq = listOf(q, "$deityWord songs", "energetic god songs")
            val preset = if (isEnergeticMod) MoodPreset.SHAKTI_TANDAV else MoodPreset.SACRED
            return CustomSearchPlan(q, tq, pq, "$deityWord bhajan", core, moodTokens, preset, true, isRemixMod, q)
        }

        // 2. Regional / Language compound searches (e.g. "sambalpuri dance", "sad odia", "energetic telugu", "90s hindi")
        if (hasSambalpuri) {
            val core = setOf("sambalpuri", "rangabati", "dalkhai", "rasarkeli", "mantu", "chhuria", "umakanta", "jitendra", "rukshana", "shantanu", "kalahandia")
            val tq = listOf(q, "Sambalpuri hit song", "Mantu Chhuria Sambalpuri", "Umakanta Barik Sambalpuri", "Sambalpuri dance folk")
            return CustomSearchPlan(q, tq, listOf(q, "Sambalpuri Hits", "Sambalpuri Dance"), "Sambalpuri", core, moodTokens, MoodPreset.SAMBALPURI, false, isRemixMod, q)
        }
        if (hasOdia) {
            val core = setOf("odia", "oriya", "human", "humane", "sagar", "akshaya", "aseema", "kuldeep", "swayam", "ira", "diptirekha", "ananya", "abhijit")
            val modWord = when {
                isSadMod -> "sad"
                isRomanticMod -> "romantic"
                isEnergeticMod || isRemixMod -> "dance"
                else -> "melody"
            }
            val tq = listOf(q, "Odia $modWord song", "Human Sagar Odia $modWord", "Odia evergreen $modWord", "Swayam Padhi Odia")
            return CustomSearchPlan(q, tq, listOf(q, "Odia $modWord songs", "Odia Hits"), "Odia $modWord", core, moodTokens, MoodPreset.ODIA, false, isRemixMod, q)
        }
        if (hasTelugu || hasTamil) {
            val lang = if (hasTamil) "Tamil" else "Telugu"
            val core = setOf(lang.lowercase(Locale.US), "anirudh", "sid", "sriram", "devi", "thaman", "keeravani", "rahman", "tollywood", "kollywood")
            val tq = listOf(q, "$lang melody hit", "Anirudh $lang", "Sid Sriram $lang", "Devi Sri Prasad $lang")
            return CustomSearchPlan(q, tq, listOf(q, "$lang Hits"), "$lang hits", core, moodTokens, MoodPreset.SOUTH_FOLK, false, isRemixMod, q)
        }
        if (hasClassical) {
            val core = setOf("classical", "raga", "raag", "sitar", "bansuri", "santoor", "flute", "tabla", "carnatic", "hindustani", "odissi", "chaurasia")
            val tq = listOf(q, "Indian classical flute bansuri", "Hindustani classical raga", "Carnatic classical vocal", "Hariprasad Chaurasia")
            return CustomSearchPlan(q, tq, listOf(q, "Indian Classical Ragas"), "Indian classical", core, moodTokens, MoodPreset.CLASSICAL, false, false, q)
        }
        if (hasHindi) {
            val modWord = when {
                isEnergeticMod -> "energetic"
                isSadMod -> "sad"
                isRomanticMod -> "romantic"
                isUnpluggedMod -> "unplugged"
                isCalmMod -> "soothing"
                else -> "hits"
            }
            val tq = listOf(q, "Hindi $modWord songs", "Bollywood $modWord", "Arijit Singh $modWord")
            val preset = when {
                isEnergeticMod -> MoodPreset.ENERGETIC
                isUnpluggedMod -> MoodPreset.UNPLUGGED
                isCalmMod -> MoodPreset.SOOTHING
                else -> MoodPreset.HINDI
            }
            return CustomSearchPlan(q, tq, listOf(q, "Hindi $modWord"), "Hindi $modWord", nonStopTokens.toSet(), moodTokens, preset, false, isRemixMod, q)
        }
        if (hasEnglish) {
            val modWord = when {
                isEnergeticMod -> "energetic rock"
                isCalmMod -> "chill acoustic"
                isSadMod -> "sad pop"
                else -> "pop rock hits"
            }
            val tq = listOf(q, "English $modWord", "Coldplay Imagine Dragons", "OneRepublic Ed Sheeran")
            return CustomSearchPlan(q, tq, listOf(q, "English $modWord"), "English $modWord", nonStopTokens.toSet(), moodTokens, MoodPreset.ENGLISH, false, isRemixMod, q)
        }

        // 3. Pure mood-only shortcuts ("love", "energetic", "sad", "gym")
        if (low == "love" || low == "romantic") {
            return CustomSearchPlan(
                q,
                listOf("Hindi romantic melody", "Arijit Singh romantic", "Shreya Ghoshal love song", "Odia romantic song"),
                listOf("Hindi Romantic Hits", "Bollywood Love Songs"),
                "Hindi romantic",
                setOf("love", "romantic", "ishq", "pyaar", "tum", "dil"),
                moodTokens,
                MoodPreset.HINDI,
                false,
                false,
                "Hindi romantic love songs"
            )
        }
        if (low == "energy" || low == "energetic" || low == "gym" || low == "workout") {
            return CustomSearchPlan(
                q,
                listOf("energetic motivational rock", "Hindi high energy anthem", "Anirudh Ravichander energetic", "Narci energetic", "workout upbeat rock pop"),
                listOf("Hindi Workout Energetic", "High Energy Gym Anthems"),
                "energetic workout",
                setOf("energetic", "energy", "workout", "gym", "rock", "anthem", "power"),
                moodTokens,
                MoodPreset.ENERGETIC,
                false,
                isRemixMod,
                "energetic workout songs"
            )
        }

        // 4. General / Artist / Specific Song / Free-form query — keep user's exact query FIRST!
        val tq = listOf(q, "$q songs", "$q best")
        val pq = listOf(q, "$q songs")
        val inferred = when {
            isRemixMod -> MoodPreset.DJ_EDM
            isUnpluggedMod -> MoodPreset.UNPLUGGED
            isCalmMod -> MoodPreset.SOOTHING
            else -> null
        }
        return CustomSearchPlan(
            rawQuery = q,
            trackQueries = tq,
            playlistQueries = pq,
            albumQuery = q,
            coreTokens = nonStopTokens.toSet(),
            moodTokens = moodTokens,
            inferredPreset = inferred,
            isSacredSearch = false,
            allowRemixes = isRemixMod,
            ytMusicQuery = q
        )
    }

    /** Smart query expansion for the widget's 🔍 Quick Mood Search button. */
    fun expandCustomSearchQueries(rawQuery: String): List<String> = buildCustomSearchPlan(rawQuery).trackQueries

    private data class Quad<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)

    /** BeatWall v31.0 — Movie Soundtrack & Actor Goldmine Album Queries (wired into searchAlbumsAndFetchTracks). */
    fun albumQueriesForPreset(preset: MoodPreset, microSlot: MicroSlot? = null): List<String> {
        if (preset == MoodPreset.AUTO_PILOT && microSlot?.isSacredLocked == true) return emptyList()
        return when (preset) {
            MoodPreset.ODIA -> listOf(
                "Sundargarh Ra Salman Khan", "Daman Odia", "Sister Sridevi Odia",
                "Local Toka Love Chokha", "Romeo The Lover Boy Odia", "Chocolate Odia",
                "Love Station Odia", "Abhimanyu Odia", "Balunga Toka Odia", "Pagala Premi Odia"
            )
            MoodPreset.GOLD_2000S -> listOf(
                "Jannat", "Jannat 2", "Awarapan", "Murder 2", "Gangster", "Woh Lamhe",
                "Raaz", "Raaz 2", "Haunted 3D", "1920 Evil Returns", "Bhool Bhulaiyaa",
                "Tum Mile", "Crook", "Once Upon A Time In Mumbaai", "Aashiqui 2", "Rockstar"
            )
            MoodPreset.HINDI -> listOf(
                "Haunted 3D", "1920 Evil Returns", "Raaz Reboot", "Khamoshiyan",
                "Bhool Bhulaiyaa 2", "Ek Villain", "Aashiqui 2", "Yeh Jawaani Hai Deewani",
                "Tamasha", "Barfi", "Ae Dil Hai Mushkil", "Kal Ho Naa Ho", "Veer-Zaara"
            )
            MoodPreset.SOUTH_FOLK -> listOf(
                "Pushpa 2", "Ala Vaikunthapurramuloo", "Baahubali", "RRR", "Devara",
                "Leo", "Vikram", "Jailer", "Salaar", "KGF Chapter 2", "Sita Ramam", "Hi Nanna", "96"
            )
            MoodPreset.MONSOON_DRIVE -> listOf(
                "Yeh Jawaani Hai Deewani", "Tamasha", "Barfi", "Aashiqui 2", "Dil Chahta Hai", "Tum Mile"
            )
            MoodPreset.AUTO_PILOT -> when (microSlot) {
                MicroSlot.MIDDAY_HOME_1PM -> listOf("Jannat", "Awarapan", "Sundargarh Ra Salman Khan", "Raaz", "Sister Sridevi Odia", "Bhool Bhulaiyaa")
                MicroSlot.EVENING_SAMBALPURI_5PM -> listOf("Rangabati Sambalpuri", "Mantu Chhuria Sambalpuri", "Umakanta Barik Sambalpuri", "Sambalpuri Superhits")
                MicroSlot.NIGHT_HOME_8PM -> listOf("Haunted 3D", "1920 Evil Returns", "Murder 2", "Aashiqui 2", "Rockstar", "Tamasha")
                else -> listOf("Yeh Jawaani Hai Deewani", "Aashiqui 2", "Sundargarh Ra Salman Khan", "Pushpa 2")
            }
            else -> emptyList()
        }
    }

    /** BeatWall v26.0 — Strict genre-purity gate for blending Liked Songs into mood queues. */
    fun doesTrackMatchMood(preset: MoodPreset, trackName: String, artistName: String, albumName: String): Boolean {
        val hay = "$trackName $artistName $albumName".lowercase(Locale.US)
        return when (preset) {
            MoodPreset.AUTO_PILOT -> true
            MoodPreset.SACRED -> isMorningSacredVerified(trackName, artistName, albumName) &&
                !SHAKTI_POWER_SIGNATURE_REGEX.containsMatchIn(hay)
            MoodPreset.SHAKTI_TANDAV -> isSacredTrackAllowed(trackName, artistName, albumName) &&
                !SERENE_TEMPLE_SIGNATURE_REGEX.containsMatchIn(hay) &&
                SHAKTI_POWER_SIGNATURE_REGEX.containsMatchIn(hay)
            MoodPreset.VEDIC_MANTRAS -> isVedicTrackClean(trackName, artistName, albumName)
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
            MoodPreset.MASHUPS -> MASHUP_POSITIVE_REGEX.containsMatchIn(hay)
        }
    }

    /** BeatWall v27.4 — Genre-Matched Living Biome mapping (all 14 moods). */
    fun preferredBiomeForMood(preset: MoodPreset): WorldBiome? = when (preset) {
        MoodPreset.SACRED -> WorldBiome.ODISHA_BANYAN_GHAT
        MoodPreset.SHAKTI_TANDAV -> WorldBiome.VOLCANIC_CALDERA
        MoodPreset.VEDIC_MANTRAS -> WorldBiome.ODISHA_BANYAN_GHAT
        MoodPreset.CLASSICAL -> WorldBiome.HIMALAYAN_MONASTERY
        MoodPreset.SOOTHING -> WorldBiome.AURORA_FJORD
        MoodPreset.UNPLUGGED -> WorldBiome.KYOTO_TORII
        MoodPreset.DJ_EDM -> WorldBiome.VOLCANIC_CALDERA
        MoodPreset.ENERGETIC -> WorldBiome.FIREWATCH_LOOKOUT
        MoodPreset.SAMBALPURI -> WorldBiome.VALLEY_STAG
        MoodPreset.ODIA -> WorldBiome.ODISHA_BANYAN_GHAT
        MoodPreset.SOUTH_FOLK -> WorldBiome.EMERALD_SAVANNA
        MoodPreset.HINDI -> WorldBiome.CAPPADOCIA_BALLOONS
        MoodPreset.ENGLISH -> WorldBiome.HIGHLAND_LOCH
        MoodPreset.GOLD_2000S -> WorldBiome.SAND_DUNES
        MoodPreset.MONSOON_DRIVE -> WorldBiome.COASTAL_OCEAN
        MoodPreset.MASHUPS -> WorldBiome.SANTORINI_CLIFFSIDE
        MoodPreset.AUTO_PILOT -> null
    }
}
