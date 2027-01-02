package com.beatwall.lyrics

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.os.Build
import android.app.TimePickerDialog
import android.app.WallpaperManager
import android.app.job.JobScheduler
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import com.beatwall.lyrics.spotify.MoodDialWidgetProvider
import com.beatwall.lyrics.spotify.MoodPlayerPref
import com.beatwall.lyrics.spotify.MoodPreset
import com.beatwall.lyrics.spotify.SleepFadeController
import com.beatwall.lyrics.spotify.SpotifyAuthManager
import com.beatwall.lyrics.spotify.SpotifyMoodEngine
import com.beatwall.lyrics.spotify.SpotifyPrefsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.location.Geocoder
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), MediaSessionTracker.Listener, PhotoVaultManager.Listener {

    private lateinit var cardNotif: View
    private lateinit var cardBattery: View
    private lateinit var cardNowPlaying: View
    private lateinit var imgCurrentCover: ImageView
    private lateinit var txtCurrentTitle: TextView
    private lateinit var txtCurrentArtist: TextView
    private lateinit var txtActiveDot: TextView

    // Mode switcher & sections
    private lateinit var btnModeAura: Button
    private lateinit var btnModeBiomes: Button
    private lateinit var sectionAura: View
    private lateinit var sectionBiomes: View

    // Navigation & panels
    private lateinit var txtHeaderTitle: TextView
    private lateinit var btnToggleSettings: Button
    private lateinit var panelMain: View
    private lateinit var panelSettings: View
    private var showingSettings = false

    // Infinite 4K Gallery controls
    private lateinit var txtGalleryStatus: TextView
    private lateinit var imgCurrentWallpaper: ImageView
    private lateinit var txtWallpaperSource: TextView
    private lateinit var txtWallpaperTitle: TextView
    private lateinit var btnFavPhoto: Button
    private lateinit var btnBanPhoto: Button
    private lateinit var btnNextPhoto: Button
    private lateinit var btnSyncGallery: Button
    private lateinit var btnDownloadMore: Button
    private lateinit var txtLyricsOffsetValue: TextView
    private lateinit var seekLyricsOffset: SeekBar
    private lateinit var btnResetLyricsOffset: Button
    private lateinit var btnClearLyricsCache: Button
    private lateinit var txtBeatAudioStatus: TextView
    private lateinit var btnEnableBeatAudio: Button
    private lateinit var btnScriptAuto: Button
    private lateinit var btnScriptRomanized: Button
    private lateinit var btnScriptNative: Button
    private lateinit var txtSmartSenseStatus: TextView
    private lateinit var btnToggleSmartSense: Button
    private lateinit var txtWeeklyPulse: TextView
    private lateinit var btnSaveLyricLine: Button
    private lateinit var btnShareLyricCard: Button
    private lateinit var btnSrcBing: Button
    private lateinit var btnSrcSpotlight: Button
    private lateinit var btnSrcWikimedia: Button
    private lateinit var btnSrcNasa: Button
    private lateinit var btnSrcUnsplash: Button
    private lateinit var btnSrcPixabay: Button
    private lateinit var btnSrcEarthView: Button
    private lateinit var btnSrcReddit: Button
    private lateinit var btnSrcEsa: Button
    private lateinit var btnSrcMuseums: Button
    private lateinit var btnSrcSmithsonian: Button
    private lateinit var btnNightDark: Button
    private lateinit var txtWeatherLiveBadge: TextView
    private lateinit var btnWeatherLockHome: Button
    private lateinit var btnWeatherLockOnly: Button
    private lateinit var btnWeatherOff: Button
    private lateinit var btnIntensitySubtle: Button
    private lateinit var btnIntensityNormal: Button
    private lateinit var btnIntensityVivid: Button
    private lateinit var btnWeatherPreview: Button
    private lateinit var edtUnsplashKey: EditText
    private lateinit var edtNasaKey: EditText
    private lateinit var edtPixabayKey: EditText
    private lateinit var btnSaveKeys: Button
    private lateinit var btnTestKeys: Button
    private lateinit var txtKeyTestResult: TextView
    private lateinit var txtSpotifyStatus: TextView
    private lateinit var btnCopySpotifyUri: Button
    private lateinit var edtSpotifyClientId: EditText
    private lateinit var btnAiDjToggle: Button
    private lateinit var edtGeminiApiKey: EditText
    private lateinit var edtGeminiModelId: EditText
    private lateinit var edtGroqApiKey: EditText
    private lateinit var edtGroqModelId: EditText
    private lateinit var btnSaveTestAiKeys: Button
    private lateinit var txtAiDjStatus: TextView
    private lateinit var btnDiscoveryPure: Button
    private lateinit var btnDiscoveryBalanced: Button
    private lateinit var btnPlayerAuto: Button
    private lateinit var btnPlayerSpotify: Button
    private lateinit var btnPlayerYtMusic: Button
    private lateinit var btnSpotifyConnect: Button
    private lateinit var btnSpotifyAutoPilot: Button
    private lateinit var btnBtAutoPlayDevices: Button
    private lateinit var btnMuteCurrentArtist: Button
    private lateinit var btnCarDefaultMood: Button
    private lateinit var btnBudsDefaultMood: Button
    private lateinit var btnSleepFadeConfig: Button
    private lateinit var btnManageDjBrain: Button
    private lateinit var btnSensoryExtras: Button
    private lateinit var btnCopyDriveLog: Button
    private val btPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) showBluetoothDevicePicker()
        else Toast.makeText(this, "Nearby devices permission needed to pick Buds/Car", Toast.LENGTH_SHORT).show()
    }
    private val moodUiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var galleryThumbJob: Job? = null

    // Living Biomes & Sky controls
    private lateinit var txtLocationCity: TextView
    private lateinit var txtSkyMetrics: TextView
    private lateinit var edtCityInput: EditText
    private lateinit var btnPickTime: Button
    private lateinit var btnWorldDropdown: Button
    private lateinit var txtAlmanacHeader: TextView
    private lateinit var txtAlmanacBody: TextView
    private lateinit var btnSetWallpaper: Button

    private val locationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            detectCoarseLocation()
        } else {
            Toast.makeText(this, "Location permission denied; using saved city", Toast.LENGTH_SHORT).show()
        }
    }

    private val audioPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        updateBeatAudioUi()
        if (granted) {
            Toast.makeText(this, "Live Beat Reactivity enabled!", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Using smooth organic mode instead", Toast.LENGTH_SHORT).show()
        }
    }



    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.beatwall.lyrics.spotify.DriveDiagnosticsLog.installCrashHandler(applicationContext)
        setContentView(R.layout.activity_main)

        // Prevent Android 15 edge-to-edge status bar / navigation bar overlap
        val rootScroll = findViewById<View>(R.id.rootScroll)
        ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        cardNotif = findViewById(R.id.cardNotif)
        cardBattery = findViewById(R.id.cardBattery)
        cardNowPlaying = findViewById(R.id.cardNowPlaying)
        imgCurrentCover = findViewById(R.id.imgCurrentCover)
        txtCurrentTitle = findViewById(R.id.txtCurrentTitle)
        txtCurrentArtist = findViewById(R.id.txtCurrentArtist)
        txtActiveDot = findViewById(R.id.txtActiveDot)

        btnModeAura = findViewById(R.id.btnModeAura)
        btnModeBiomes = findViewById(R.id.btnModeBiomes)
        sectionAura = findViewById(R.id.sectionAura)
        sectionBiomes = findViewById(R.id.sectionBiomes)

        txtHeaderTitle = findViewById(R.id.txtHeaderTitle)
        btnToggleSettings = findViewById(R.id.btnToggleSettings)
        panelMain = findViewById(R.id.panelMain)
        panelSettings = findViewById(R.id.panelSettings)

        txtGalleryStatus = findViewById(R.id.txtGalleryStatus)
        imgCurrentWallpaper = findViewById(R.id.imgCurrentWallpaper)
        txtWallpaperSource = findViewById(R.id.txtWallpaperSource)
        txtWallpaperTitle = findViewById(R.id.txtWallpaperTitle)
        btnFavPhoto = findViewById(R.id.btnFavPhoto)
        btnBanPhoto = findViewById(R.id.btnBanPhoto)
        btnNextPhoto = findViewById(R.id.btnNextPhoto)
        btnSyncGallery = findViewById(R.id.btnSyncGallery)
        btnDownloadMore = findViewById(R.id.btnDownloadMore)
        txtLyricsOffsetValue = findViewById(R.id.txtLyricsOffsetValue)
        seekLyricsOffset = findViewById(R.id.seekLyricsOffset)
        btnResetLyricsOffset = findViewById(R.id.btnResetLyricsOffset)
        btnClearLyricsCache = findViewById(R.id.btnClearLyricsCache)
        txtBeatAudioStatus = findViewById(R.id.txtBeatAudioStatus)
        btnEnableBeatAudio = findViewById(R.id.btnEnableBeatAudio)
        btnScriptAuto = findViewById(R.id.btnScriptAuto)
        btnScriptRomanized = findViewById(R.id.btnScriptRomanized)
        btnScriptNative = findViewById(R.id.btnScriptNative)
        txtSmartSenseStatus = findViewById(R.id.txtSmartSenseStatus)
        btnToggleSmartSense = findViewById(R.id.btnToggleSmartSense)
        txtWeeklyPulse = findViewById(R.id.txtWeeklyPulse)
        btnSaveLyricLine = findViewById(R.id.btnSaveLyricLine)
        btnShareLyricCard = findViewById(R.id.btnShareLyricCard)
        VaultSyncWorker.schedulePeriodicSync(this)
        btnSrcBing = findViewById(R.id.btnSrcBing)
        btnSrcSpotlight = findViewById(R.id.btnSrcSpotlight)
        btnSrcWikimedia = findViewById(R.id.btnSrcWikimedia)
        btnSrcNasa = findViewById(R.id.btnSrcNasa)
        btnSrcUnsplash = findViewById(R.id.btnSrcUnsplash)
        btnSrcPixabay = findViewById(R.id.btnSrcPixabay)
        btnSrcEarthView = findViewById(R.id.btnSrcEarthView)
        btnSrcReddit = findViewById(R.id.btnSrcReddit)
        btnSrcEsa = findViewById(R.id.btnSrcEsa)
        btnSrcMuseums = findViewById(R.id.btnSrcMuseums)
        btnSrcSmithsonian = findViewById(R.id.btnSrcSmithsonian)
        btnNightDark = findViewById(R.id.btnNightDark)
        txtWeatherLiveBadge = findViewById(R.id.txtWeatherLiveBadge)
        btnWeatherLockHome = findViewById(R.id.btnWeatherLockHome)
        btnWeatherLockOnly = findViewById(R.id.btnWeatherLockOnly)
        btnWeatherOff = findViewById(R.id.btnWeatherOff)
        btnIntensitySubtle = findViewById(R.id.btnIntensitySubtle)
        btnIntensityNormal = findViewById(R.id.btnIntensityNormal)
        btnIntensityVivid = findViewById(R.id.btnIntensityVivid)
        btnWeatherPreview = findViewById(R.id.btnWeatherPreview)
        edtUnsplashKey = findViewById(R.id.edtUnsplashKey)
        edtNasaKey = findViewById(R.id.edtNasaKey)
        edtPixabayKey = findViewById(R.id.edtPixabayKey)
        btnSaveKeys = findViewById(R.id.btnSaveKeys)
        btnTestKeys = findViewById(R.id.btnTestKeys)
        txtKeyTestResult = findViewById(R.id.txtKeyTestResult)
        txtSpotifyStatus = findViewById(R.id.txtSpotifyStatus)
        btnCopySpotifyUri = findViewById(R.id.btnCopySpotifyUri)
        edtSpotifyClientId = findViewById(R.id.edtSpotifyClientId)
        btnAiDjToggle = findViewById(R.id.btnAiDjToggle)
        edtGeminiApiKey = findViewById(R.id.edtGeminiApiKey)
        edtGeminiModelId = findViewById(R.id.edtGeminiModelId)
        edtGroqApiKey = findViewById(R.id.edtGroqApiKey)
        edtGroqModelId = findViewById(R.id.edtGroqModelId)
        btnSaveTestAiKeys = findViewById(R.id.btnSaveTestAiKeys)
        txtAiDjStatus = findViewById(R.id.txtAiDjStatus)
        btnDiscoveryPure = findViewById(R.id.btnDiscoveryPure)
        btnDiscoveryBalanced = findViewById(R.id.btnDiscoveryBalanced)
        btnPlayerAuto = findViewById(R.id.btnPlayerAuto)
        btnPlayerSpotify = findViewById(R.id.btnPlayerSpotify)
        btnPlayerYtMusic = findViewById(R.id.btnPlayerYtMusic)
        btnSpotifyConnect = findViewById(R.id.btnSpotifyConnect)
        btnSpotifyAutoPilot = findViewById(R.id.btnSpotifyAutoPilot)
        btnBtAutoPlayDevices = findViewById(R.id.btnBtAutoPlayDevices)
        btnMuteCurrentArtist = findViewById(R.id.btnMuteCurrentArtist)
        btnCarDefaultMood = findViewById(R.id.btnCarDefaultMood)
        btnBudsDefaultMood = findViewById(R.id.btnBudsDefaultMood)
        btnSleepFadeConfig = findViewById(R.id.btnSleepFadeConfig)
        btnManageDjBrain = findViewById(R.id.btnManageDjBrain)
        btnSensoryExtras = findViewById(R.id.btnSensoryExtras)
        btnCopyDriveLog = findViewById(R.id.btnCopyDriveLog)


        txtLocationCity = findViewById(R.id.txtLocationCity)
        txtSkyMetrics = findViewById(R.id.txtSkyMetrics)
        edtCityInput = findViewById(R.id.edtCityInput)
        btnPickTime = findViewById(R.id.btnPickTime)
        btnWorldDropdown = findViewById(R.id.btnWorldDropdown)
        txtAlmanacHeader = findViewById(R.id.txtAlmanacHeader)
        txtAlmanacBody = findViewById(R.id.txtAlmanacBody)
        findViewById<View>(R.id.cardAlmanac).setOnClickListener {
            val open = txtAlmanacBody.visibility == View.VISIBLE
            txtAlmanacBody.visibility = if (open) View.GONE else View.VISIBLE
            txtAlmanacHeader.text = if (open) "Today's Sky & Odia Panchangam ▾" else "Today's Sky & Odia Panchangam ▴"
        }
        btnSetWallpaper = findViewById(R.id.btnSetWallpaper)

        // Permissions
        findViewById<Button>(R.id.btnNotifAccess).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.btnBattery).setOnClickListener {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }

        // Mode switcher: Luminous Aura (100% automated) vs Living Biomes
        btnModeAura.setOnClickListener {
            AuraPreferences.setWallpaperMode(this, WallpaperMode.AURA)
            updateModeUi()
        }
        btnModeBiomes.setOnClickListener {
            AuraPreferences.setWallpaperMode(this, WallpaperMode.BIOMES)
            updateModeUi()
        }

        // Clean Settings toggle + Back gesture support
        fun setSettingsOpen(open: Boolean) {
            showingSettings = open
            panelMain.visibility = if (open) View.GONE else View.VISIBLE
            panelSettings.visibility = if (open) View.VISIBLE else View.GONE
            txtHeaderTitle.text = if (open) "Settings" else "BeatWall"
            btnToggleSettings.text = if (open) "Done" else "Settings"
        }
        btnToggleSettings.setOnClickListener { setSettingsOpen(!showingSettings) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (showingSettings) {
                    setSettingsOpen(false)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        // Gallery controls
        val vault = PhotoVaultManager.getInstance(applicationContext)
        val gCfg = GalleryPreferences.load(this)
        edtUnsplashKey.setText(gCfg.unsplashKey)
        edtNasaKey.setText(gCfg.nasaKey)
        edtPixabayKey.setText(gCfg.pixabayKey)
        refreshSourcePills()

        fun bindToggle(btn: Button, key: String, getCur: (GalleryConfig) -> Boolean) {
            btn.setOnClickListener {
                val cur = getCur(GalleryPreferences.load(this))
                GalleryPreferences.setBool(this, key, !cur)
                refreshSourcePills()
            }
        }
        bindToggle(btnSrcBing, GalleryPreferences.KEY_SRC_BING) { it.srcBing }
        bindToggle(btnSrcSpotlight, GalleryPreferences.KEY_SRC_SPOTLIGHT) { it.srcSpotlight }
        bindToggle(btnSrcWikimedia, GalleryPreferences.KEY_SRC_WIKIMEDIA) { it.srcWikimedia }
        bindToggle(btnSrcNasa, GalleryPreferences.KEY_SRC_NASA) { it.srcNasa }
        bindToggle(btnSrcUnsplash, GalleryPreferences.KEY_SRC_UNSPLASH) { it.srcUnsplash }
        bindToggle(btnSrcPixabay, GalleryPreferences.KEY_SRC_PIXABAY) { it.srcPixabay }
        bindToggle(btnSrcEarthView, GalleryPreferences.KEY_SRC_EARTHVIEW) { it.srcEarthView }
        bindToggle(btnSrcReddit, GalleryPreferences.KEY_SRC_REDDIT) { it.srcRedditPhoto }
        bindToggle(btnSrcEsa, GalleryPreferences.KEY_SRC_ESA) { it.srcEsaWebb }
        bindToggle(btnSrcMuseums, GalleryPreferences.KEY_SRC_MUSEUMS) { it.srcMuseums }
        bindToggle(btnSrcSmithsonian, GalleryPreferences.KEY_SRC_SMITHSONIAN) { it.srcSmithsonian }
        bindToggle(btnNightDark, GalleryPreferences.KEY_NIGHT_DARK) { it.nightDarkMode }

        // Ambient Weather placement, intensity & preview controls
        btnWeatherLockHome.setOnClickListener {
            GalleryPreferences.setInt(this, GalleryPreferences.KEY_WEATHER_PLACEMENT, WeatherPlacement.LOCK_AND_HOME.id)
            refreshSourcePills()
        }
        btnWeatherLockOnly.setOnClickListener {
            GalleryPreferences.setInt(this, GalleryPreferences.KEY_WEATHER_PLACEMENT, WeatherPlacement.LOCK_ONLY.id)
            refreshSourcePills()
        }
        btnWeatherOff.setOnClickListener {
            GalleryPreferences.setInt(this, GalleryPreferences.KEY_WEATHER_PLACEMENT, WeatherPlacement.OFF.id)
            refreshSourcePills()
        }
        btnIntensitySubtle.setOnClickListener {
            GalleryPreferences.setInt(this, GalleryPreferences.KEY_WEATHER_INTENSITY, WeatherIntensity.SUBTLE.id)
            refreshSourcePills()
        }
        btnIntensityNormal.setOnClickListener {
            GalleryPreferences.setInt(this, GalleryPreferences.KEY_WEATHER_INTENSITY, WeatherIntensity.NORMAL.id)
            refreshSourcePills()
        }
        btnIntensityVivid.setOnClickListener {
            GalleryPreferences.setInt(this, GalleryPreferences.KEY_WEATHER_INTENSITY, WeatherIntensity.VIVID.id)
            refreshSourcePills()
        }
        btnWeatherPreview.setOnClickListener {
            val modes = AmbientAtmosphere.values()
            val labels = modes.map { it.label }.toTypedArray()
            val currentIdx = modes.indexOf(GalleryPreferences.load(this).weatherPreview).coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("Ambient Atmosphere")
                .setSingleChoiceItems(labels, currentIdx) { dlg, which ->
                    GalleryPreferences.setInt(this, GalleryPreferences.KEY_WEATHER_PREVIEW, modes[which].id)
                    refreshSourcePills()
                    dlg.dismiss()
                }
                .show()
        }

        btnSaveKeys.setOnClickListener {
            GalleryPreferences.saveKeys(
                this,
                edtUnsplashKey.text.toString(),
                edtNasaKey.text.toString(),
                edtPixabayKey.text.toString()
            )
            Toast.makeText(this, "Keys saved — refreshing photos", Toast.LENGTH_SHORT).show()
            vault.triggerSync(force = true)
        }

        btnTestKeys.setOnClickListener {
            btnTestKeys.isEnabled = false
            txtKeyTestResult.text = "Checking..."
            vault.testApiKeys(
                edtUnsplashKey.text.toString(),
                edtNasaKey.text.toString(),
                edtPixabayKey.text.toString()
            ) { report ->
                runOnUiThread {
                    btnTestKeys.isEnabled = true
                    txtKeyTestResult.text = report
                }
            }
        }

        btnFavPhoto.setOnClickListener {
            val cur = vault.getCurrentMeta() ?: return@setOnClickListener
            val isFav = vault.toggleFavorite(cur.fileName)
            Toast.makeText(this, if (isFav) "Saved to Gallery (Pictures/BeatWall)" else "Removed", Toast.LENGTH_SHORT).show()
            refreshGalleryCard()
        }

        btnBanPhoto.setOnClickListener {
            val cur = vault.getCurrentMeta() ?: return@setOnClickListener
            vault.banPhoto(cur.fileName)
            AuraPreferences.bumpShuffleSeed(this)
            refreshGalleryCard()
        }

        btnNextPhoto.setOnClickListener {
            AuraPreferences.bumpShuffleSeed(this)
        }

        btnSyncGallery.setOnClickListener {
            vault.triggerSync(force = true, deepBatch = false)
            refreshGalleryCard()
        }

        btnDownloadMore.setOnClickListener {
            Toast.makeText(this, "Downloading up to 200 fresh photos...", Toast.LENGTH_SHORT).show()
            vault.triggerSync(force = true, deepBatch = true)
            refreshGalleryCard()
        }

        fun updateLyricsOffsetLabel(offsetMs: Int) {
            val sec = offsetMs / 1000f
            txtLyricsOffsetValue.text = when {
                offsetMs == 0 -> "Timing Offset: 0.0 s (Default)"
                offsetMs < 0 -> String.format(Locale.US, "Timing Offset: %.1f s (Later — Bluetooth)", sec)
                else -> String.format(Locale.US, "Timing Offset: +%.1f s (Earlier)", sec)
            }
        }
        val savedOffset = GalleryPreferences.getLyricsOffsetMs(this)
        seekLyricsOffset.progress = ((savedOffset + 2000) / 100).coerceIn(0, 40)
        updateLyricsOffsetLabel(savedOffset)
        seekLyricsOffset.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val ms = (progress - 20) * 100
                updateLyricsOffsetLabel(ms)
                if (fromUser) {
                    GalleryPreferences.setLyricsOffsetMs(this@MainActivity, ms)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        btnResetLyricsOffset.setOnClickListener {
            GalleryPreferences.setLyricsOffsetMs(this, 0)
            seekLyricsOffset.progress = 20
            updateLyricsOffsetLabel(0)
            Toast.makeText(this, "Lyrics timing reset to 0.0 s", Toast.LENGTH_SHORT).show()
        }
        btnClearLyricsCache.setOnClickListener {
            MediaSessionTracker.getInstance(applicationContext).clearLyricsCacheAndRefetch()
            Toast.makeText(this, "Lyrics cache cleared", Toast.LENGTH_SHORT).show()
        }
        btnEnableBeatAudio.setOnClickListener {
            val perm = Manifest.permission.RECORD_AUDIO
            if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Live Beat Reactivity is already active", Toast.LENGTH_SHORT).show()
            } else {
                audioPermLauncher.launch(perm)
            }
        }
        updateBeatAudioUi()

        fun selectLyricScript(pref: LyricScriptPref, label: String) {
            if (GalleryPreferences.getLyricScriptPref(this) == pref) return
            GalleryPreferences.setLyricScriptPref(this, pref)
            updateScriptPills()
            MediaSessionTracker.getInstance(applicationContext).refetchCurrentTrackLyrics()
            Toast.makeText(this, "Lyrics script: $label", Toast.LENGTH_SHORT).show()
        }
        btnScriptAuto.setOnClickListener { selectLyricScript(LyricScriptPref.AUTO, "Auto") }
        btnScriptRomanized.setOnClickListener { selectLyricScript(LyricScriptPref.ROMANIZED, "Hinglish") }
        btnScriptNative.setOnClickListener { selectLyricScript(LyricScriptPref.NATIVE, "Hindi / Native") }
        updateScriptPills()

        btnToggleSmartSense.setOnClickListener {
            val next = !GalleryPreferences.getSmartSenseEnabled(this)
            GalleryPreferences.setSmartSenseEnabled(this, next)
            updateSmartSenseUi()
            Toast.makeText(
                this,
                if (next) "S23 Ultra Smart Sense enabled" else "S23 Ultra Smart Sense paused",
                Toast.LENGTH_SHORT
            ).show()
        }
        btnSaveLyricLine.setOnClickListener {
            val st = MediaSessionTracker.getInstance(applicationContext).getCurrentState()
            if (st == null || st.title.isBlank()) {
                Toast.makeText(this, "Play a song first to save a lyric line", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val offsetMs = GalleryPreferences.getLyricsOffsetMs(this).toLong()
            val line = st.currentLyricLineText(offsetMs).ifBlank { st.title }
            val accent = st.processedArt?.lyricAccentColor ?: 0xFF7DD3FC.toInt()
            if (ListeningPulseStore.saveLyricLine(this, line, st.title, st.artist, accent)) {
                updateWeeklyPulseUi()
        updateSpotifyMoodDialUi()
        MoodDialWidgetProvider.refreshAllWidgets(applicationContext)
                Toast.makeText(this, "Saved: “${line.take(48)}”", Toast.LENGTH_SHORT).show()
            }
        }
        btnShareLyricCard.setOnClickListener {
            val st = MediaSessionTracker.getInstance(applicationContext).getCurrentState()
            val offsetMs = GalleryPreferences.getLyricsOffsetMs(this).toLong()
            val liveLine = st?.currentLyricLineText(offsetMs)?.takeIf { it.isNotBlank() }
            val appCtx = applicationContext
            btnShareLyricCard.isEnabled = false
            moodUiScope.launch {
                try {
                    val prepared = withContext(Dispatchers.Default) {
                        val saved = if (liveLine == null) ListeningPulseStore.getSavedLyrics(appCtx).firstOrNull() else null
                        val cardLine = liveLine ?: saved?.line
                        val cardTitle = if (liveLine != null) (st?.title ?: "") else (saved?.title ?: "")
                        val cardArtist = if (liveLine != null) (st?.artist ?: "") else (saved?.artist ?: "")
                        val cardAccent = if (liveLine != null) {
                            st?.processedArt?.lyricAccentColor ?: 0xFF7DD3FC.toInt()
                        } else {
                            saved?.accentColor ?: 0xFF7DD3FC.toInt()
                        }
                        if (cardLine.isNullOrBlank()) return@withContext null
                        val png = ListeningPulseStore.renderLyricCardPng(appCtx, cardLine, cardTitle, cardArtist, cardAccent)
                        val uri = FileProvider.getUriForFile(appCtx, "${appCtx.packageName}.fileprovider", png)
                        Triple(cardLine, cardTitle, uri)
                    }
                    if (isFinishing || isDestroyed) return@launch
                    if (prepared == null) {
                        Toast.makeText(this@MainActivity, "Play a song with lyrics or save a line first", Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    val (cardLine, cardTitle, uri) = prepared
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "image/png"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_TEXT, "“$cardLine” — $cardTitle")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(share, "Share BeatWall Lyric Card"))
                } catch (_: Throwable) {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@MainActivity, "Could not share lyric card", Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    if (!isFinishing && !isDestroyed) {
                        btnShareLyricCard.isEnabled = true
                    }
                }
            }
        }
        updateSmartSenseUi()
        updateWeeklyPulseUi()

        // Living Biomes & Sky controls
        findViewById<Button>(R.id.btnDetectCity).setOnClickListener {
            val perm = Manifest.permission.ACCESS_COARSE_LOCATION
            if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
                detectCoarseLocation()
            } else {
                locationPermLauncher.launch(perm)
            }
        }
        findViewById<Button>(R.id.btnSetCity).setOnClickListener {
            val query = edtCityInput.text.toString().trim()
            if (query.isNotEmpty()) {
                geocodeCityName(query)
            }
        }

        btnPickTime.setOnClickListener {
            val prevMin = LocationStore.getPreviewMinute(this)
            val cal = Calendar.getInstance()
            val initHour = if (prevMin >= 0) prevMin / 60 else cal.get(Calendar.HOUR_OF_DAY)
            val initMin = if (prevMin >= 0) prevMin % 60 else cal.get(Calendar.MINUTE)
            TimePickerDialog(this, { _, hourOfDay, minute ->
                LocationStore.setPreviewMinute(this, hourOfDay * 60 + minute)
                updatePreviewButtons()
                refreshSkyCard()
            }, initHour, initMin, false).show()
        }

        findViewById<Button>(R.id.btnPrevLive).setOnClickListener {
            LocationStore.setPreviewMinute(this, -1)
            LocationStore.setPreviewDayOfYear(this, -1)
            updatePreviewButtons()
            refreshSkyCard()
            Toast.makeText(this, "Live sky restored", Toast.LENGTH_SHORT).show()
        }

        btnWorldDropdown.setOnClickListener {
            val biomes = WorldBiome.values()
            val labels = Array(biomes.size + 1) { i ->
                if (i == 0) "Today (Live Daily Rotation)" else "${i}. ${biomes[i - 1].title}"
            }
            val savedDay = LocationStore.getPreviewDayOfYear(this)
            val checked = if (savedDay in 1..biomes.size) savedDay else 0
            AlertDialog.Builder(this)
                .setTitle("Select World Biome")
                .setSingleChoiceItems(labels, checked) { dialog, which ->
                    val dayVal = if (which == 0) -1 else which
                    LocationStore.setPreviewDayOfYear(this, dayVal)
                    updatePreviewButtons()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        btnSetWallpaper.setOnClickListener {
            val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
                putExtra(
                    WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                    ComponentName(this@MainActivity, BeatWallService::class.java)
                )
            }
            startActivity(intent)
        }

        setupSettingsAccordions()
        setupSpotifyMoodDialCard()
        handleSpotifyIntentIfPresent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSpotifyIntentIfPresent(intent)
    }

    private fun setupSettingsAccordions() {
        fun wireAccordion(headerId: Int, bodyId: Int, collapsedLabel: String, expandedLabel: String) {
            val header = findViewById<TextView>(headerId)
            val body = findViewById<View>(bodyId)
            header.setOnClickListener {
                val show = body.visibility != View.VISIBLE
                body.visibility = if (show) View.VISIBLE else View.GONE
                header.text = if (show) expandedLabel else collapsedLabel
            }
        }
        wireAccordion(
            R.id.headerSourcesAccordion,
            R.id.bodySourcesAccordion,
            "Wallpaper Sources (11 Curated) ▾",
            "Wallpaper Sources (11 Curated) ▴"
        )
        wireAccordion(
            R.id.headerApiKeysAccordion,
            R.id.bodyApiKeysAccordion,
            "Wallpaper API Keys (Saved) ▾",
            "Wallpaper API Keys (Saved) ▴"
        )
        wireAccordion(
            R.id.headerDevicesBrainAccordion,
            R.id.bodyDevicesBrainAccordion,
            "Devices, Car & DJ Brain ▸",
            "Devices, Car & DJ Brain ▾"
        )
        wireAccordion(
            R.id.headerPulseActionsAccordion,
            R.id.bodyPulseActionsAccordion,
            "Lyric Card Actions ▸",
            "Lyric Card Actions ▾"
        )
        wireAccordion(
            R.id.headerWeatherAccordion,
            R.id.bodyWeatherAccordion,
            "Weather Controls ▸",
            "Weather Controls ▾"
        )
        val headerSpotifySetup = findViewById<TextView>(R.id.headerSpotifySetupAccordion)
        val bodySpotifySetup = findViewById<View>(R.id.bodySpotifySetupAccordion)
        val spotifyConnectedInitially = SpotifyPrefsStore.isConnected(this)
        bodySpotifySetup.visibility = if (spotifyConnectedInitially) View.GONE else View.VISIBLE
        headerSpotifySetup.text = if (spotifyConnectedInitially) {
            "Spotify Account & Setup ▸"
        } else {
            "Spotify Account & Setup ▾"
        }
        headerSpotifySetup.setOnClickListener {
            val open = bodySpotifySetup.visibility != View.VISIBLE
            bodySpotifySetup.visibility = if (open) View.VISIBLE else View.GONE
            headerSpotifySetup.text = if (open) "Spotify Account & Setup ▾" else "Spotify Account & Setup ▸"
        }

        wireAccordion(
            R.id.headerLyricsOffsetAccordion,
            R.id.bodyLyricsOffsetAccordion,
            "Advanced Lyrics Timing & Cache ▾",
            "Advanced Lyrics Timing & Cache ▴"
        )
    }

    private fun setupSpotifyMoodDialCard() {
        edtSpotifyClientId.setText(SpotifyPrefsStore.getClientId(this))
        edtGeminiApiKey.setText(SpotifyPrefsStore.getGeminiApiKey(this))
        edtGeminiModelId.setText(SpotifyPrefsStore.getGeminiModelId(this))
        edtGroqApiKey.setText(SpotifyPrefsStore.getGroqApiKey(this))
        edtGroqModelId.setText(SpotifyPrefsStore.getGroqModelId(this))

        fun refreshAiDjUi() {
            val on = SpotifyPrefsStore.isAiDjEnabled(this)
            btnAiDjToggle.text = if (on) "AI DJ Brain: ON (Hybrid)" else "AI DJ Brain: OFF (Offline Local Only)"
            btnAiDjToggle.backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor(if (on) "#4ADE80" else "#334155")
            )
            btnAiDjToggle.setTextColor(Color.parseColor(if (on) "#052E16" else "#E2E8F0"))
            val hasG = SpotifyPrefsStore.getGeminiApiKey(this).isNotBlank()
            val hasQ = SpotifyPrefsStore.getGroqApiKey(this).isNotBlank()
            txtAiDjStatus.text = when {
                !on -> "Tier 1 Offline Brain + ReccoBeats active (Cloud paused)"
                hasG && hasQ -> "Dual-Pass Active: Gemini (${SpotifyPrefsStore.getGeminiModelId(this)}) + Groq (${SpotifyPrefsStore.getGroqModelId(this)})"
                hasG -> "Gemini (${SpotifyPrefsStore.getGeminiModelId(this)}) + Tier 1 Local + ReccoBeats"
                hasQ -> "Groq (${SpotifyPrefsStore.getGroqModelId(this)}) + Tier 1 Local + ReccoBeats"
                else -> "Tier 1 Offline Brain + ReccoBeats Ready (paste Gemini/Groq keys for Dual-Pass)"
            }
        }
        refreshAiDjUi()

        btnAiDjToggle.setOnClickListener {
            val next = !SpotifyPrefsStore.isAiDjEnabled(this)
            SpotifyPrefsStore.setAiDjEnabled(this, next)
            refreshAiDjUi()
        }

        btnSaveTestAiKeys.setOnClickListener {
            SpotifyPrefsStore.setGeminiApiKey(this, edtGeminiApiKey.text.toString())
            SpotifyPrefsStore.setGeminiModelId(this, edtGeminiModelId.text.toString())
            SpotifyPrefsStore.setGroqApiKey(this, edtGroqApiKey.text.toString())
            SpotifyPrefsStore.setGroqModelId(this, edtGroqModelId.text.toString())
            txtAiDjStatus.text = "Testing Gemini, Groq & ReccoBeats..."
            btnSaveTestAiKeys.isEnabled = false
            Thread {
                val res = com.beatwall.lyrics.spotify.AiDjBrain.testConnectivity(applicationContext)
                runOnUiThread {
                    btnSaveTestAiKeys.isEnabled = true
                    txtAiDjStatus.text = res
                    Toast.makeText(this, "AI DJ Saved · $res", Toast.LENGTH_LONG).show()
                }
            }.start()
        }
        updateSpotifyMoodDialUi()

        btnCopySpotifyUri.setOnClickListener {
            val cm = getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("Spotify Redirect URI", SpotifyAuthManager.REDIRECT_URI))
            Toast.makeText(this, "Copied: ${SpotifyAuthManager.REDIRECT_URI}", Toast.LENGTH_SHORT).show()
        }

        btnDiscoveryPure.setOnClickListener {
            SpotifyPrefsStore.setPureExplorer(this, true)
            updateSpotifyMoodDialUi()
            Toast.makeText(this, "Discovery Mode: 100% Unheard", Toast.LENGTH_SHORT).show()
        }

        btnDiscoveryBalanced.setOnClickListener {
            SpotifyPrefsStore.setPureExplorer(this, false)
            updateSpotifyMoodDialUi()
            Toast.makeText(this, "Discovery Mode: Balanced (80% New / 20% Forgotten)", Toast.LENGTH_SHORT).show()
        }

        btnPlayerAuto.setOnClickListener {
            SpotifyPrefsStore.setPlayerPref(this, MoodPlayerPref.AUTO)
            updateSpotifyMoodDialUi()
            Toast.makeText(this, "MoodDial Player: Auto (Spotify / YT Music)", Toast.LENGTH_SHORT).show()
        }
        btnPlayerSpotify.setOnClickListener {
            SpotifyPrefsStore.setPlayerPref(this, MoodPlayerPref.SPOTIFY)
            updateSpotifyMoodDialUi()
            Toast.makeText(this, "MoodDial Player: Spotify", Toast.LENGTH_SHORT).show()
        }
        btnPlayerYtMusic.setOnClickListener {
            SpotifyPrefsStore.setPlayerPref(this, MoodPlayerPref.YT_MUSIC)
            updateSpotifyMoodDialUi()
            Toast.makeText(this, "MoodDial Player: YouTube Music (Zero-Key)", Toast.LENGTH_SHORT).show()
        }

        btnCarDefaultMood.setOnClickListener { showDeviceDefaultMoodPicker(isCar = true) }
        btnBudsDefaultMood.setOnClickListener { showDeviceDefaultMoodPicker(isCar = false) }
        btnSleepFadeConfig.setOnClickListener { showSleepFadePicker() }
        btnManageDjBrain.setOnClickListener { showDjBrainDialog() }
        btnSensoryExtras.setOnClickListener { showSensoryExtrasDialog() }
        btnCopyDriveLog.setOnClickListener {
            val allChannels = com.beatwall.lyrics.spotify.DiagChannel.values()
            val topActions = arrayOf(
                "📊 Last Drive Summary",
                "Save Full Black-Box (.txt) to Downloads",
                "★ Mark Issue Now (Bookmark)",
                "Copy Single Module…"
            )

            fun saveDiagToDownloads(picked: com.beatwall.lyrics.spotify.DiagChannel?) {
                btnCopyDriveLog.isEnabled = false
                moodUiScope.launch {
                    val savedName = withContext(Dispatchers.IO) {
                        com.beatwall.lyrics.spotify.DriveDiagnosticsLog.saveReportToDownloads(applicationContext, picked)
                    }
                    if (isDestroyed || isFinishing) return@launch
                    btnCopyDriveLog.isEnabled = true
                    if (!savedName.isNullOrBlank()) {
                        Toast.makeText(this@MainActivity, "Saved to Downloads/BeatWall/$savedName", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this@MainActivity, "Could not save log to Downloads", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            fun copyCleanChannel(picked: com.beatwall.lyrics.spotify.DiagChannel) {
                btnCopyDriveLog.isEnabled = false
                moodUiScope.launch {
                    val report = withContext(Dispatchers.IO) {
                        com.beatwall.lyrics.spotify.DriveDiagnosticsLog.buildShareableReport(applicationContext, picked, forFileExport = false)
                    }
                    if (isDestroyed || isFinishing) return@launch
                    btnCopyDriveLog.isEnabled = true
                    try {
                        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("BeatWall ${picked.label}", report))
                        Toast.makeText(this@MainActivity, "${picked.label} copied (clean)", Toast.LENGTH_LONG).show()
                    } catch (_: Throwable) {
                        Toast.makeText(this@MainActivity, "Could not copy log", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            AlertDialog.Builder(this)
                .setTitle("BeatWall Black-Box Logs")
                .setItems(topActions) { _, which ->
                    when (which) {
                        0 -> {
                            val summary = com.beatwall.lyrics.spotify.DriveDiagnosticsLog.getLastDriveSummary(applicationContext)
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Last Drive Summary")
                                .setMessage(summary)
                                .setPositiveButton("OK", null)
                                .setNeutralButton("Export Black-Box") { _, _ -> saveDiagToDownloads(null) }
                                .show()
                        }
                        1 -> saveDiagToDownloads(null)
                        2 -> {
                            com.beatwall.lyrics.spotify.DriveDiagnosticsLog.markIssueNow(applicationContext)
                            Toast.makeText(this@MainActivity, "Issue moment bookmarked in all logs", Toast.LENGTH_SHORT).show()
                        }
                        3 -> {
                            val modLabels = allChannels.map { it.label }.toTypedArray()
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Copy Module Log")
                                .setItems(modLabels) { _, idx ->
                                    copyCleanChannel(allChannels[idx])
                                }
                                .setNegativeButton("Cancel", null)
                                .show()
                        }
                    }
                }
                .setNeutralButton("Clear All Logs") { _, _ ->
                    com.beatwall.lyrics.spotify.DriveDiagnosticsLog.clear(applicationContext)
                    Toast.makeText(this, "All logs cleared", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        btnBtAutoPlayDevices.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                btPermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                showBluetoothDevicePicker()
            }
        }

        btnMuteCurrentArtist.setOnClickListener {
            val cur = MediaSessionTracker.getInstance(applicationContext).getCurrentState()
            val artist = cur?.artist?.trim().orEmpty()
            if (artist.isBlank()) {
                Toast.makeText(this, "Play a track first to mute its artist in MoodDial", Toast.LENGTH_SHORT).show()
            } else {
                SpotifyPrefsStore.muteArtist(this, artist)
                Toast.makeText(this, "Muted $artist from future MoodDial rolls", Toast.LENGTH_LONG).show()
            }
        }

        btnSpotifyConnect.setOnClickListener {
            val enteredId = edtSpotifyClientId.text.toString().trim()
            if (enteredId.isBlank()) {
                Toast.makeText(this, "Paste your Spotify Client ID first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val prevId = SpotifyPrefsStore.getClientId(this)
            if (enteredId != prevId) {
                SpotifyPrefsStore.clearAuth(this)
                SpotifyPrefsStore.setClientId(this, enteredId)
            }
            if (SpotifyPrefsStore.isConnected(this)) {
                txtSpotifyStatus.text = "Testing Spotify connection..."
                moodUiScope.launch {
                    val res = SpotifyAuthManager.testConnection(applicationContext)
                    res.onSuccess { name ->
                        txtSpotifyStatus.text = "Connected as $name · Ready for Widget & Quick Tile"
                        Toast.makeText(this@MainActivity, "Spotify OK: $name", Toast.LENGTH_SHORT).show()
                        MoodDialWidgetProvider.refreshAllWidgets(applicationContext)
                    }.onFailure {
                        val uri = SpotifyAuthManager.buildAuthorizeUri(this@MainActivity)
                        if (uri != null) startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }
                }
            } else {
                val uri = SpotifyAuthManager.buildAuthorizeUri(this)
                if (uri != null) {
                    txtSpotifyStatus.text = "Opening Spotify sign-in..."
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                }
            }
        }

        btnSpotifyConnect.setOnLongClickListener {
            val enteredId = edtSpotifyClientId.text.toString().trim()
            if (enteredId.isBlank()) {
                Toast.makeText(this, "Paste your Spotify Client ID first", Toast.LENGTH_SHORT).show()
                return@setOnLongClickListener true
            }
            SpotifyPrefsStore.setClientId(this, enteredId)
            SpotifyPrefsStore.clearAuth(this)
            SpotifyPrefsStore.invalidateLikedTracksCache(this)
            SpotifyMoodEngine.invalidateTasteAndPreWarmCache()
            val uri = SpotifyAuthManager.buildAuthorizeUri(this)
            if (uri != null) {
                txtSpotifyStatus.text = "Reconnecting Spotify..."
                Toast.makeText(this, "Opening Spotify sign-in to refresh permissions...", Toast.LENGTH_SHORT).show()
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            }
            true
        }

        btnSpotifyAutoPilot.setOnClickListener {
            SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(applicationContext)
            txtSpotifyStatus.text = "Rolling 9-Axis Circadian BeatFlow..."
            moodUiScope.launch {
                val res = SpotifyMoodEngine.triggerMood(applicationContext, MoodPreset.AUTO_PILOT)
                txtSpotifyStatus.text = res.message
                Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                MoodDialWidgetProvider.refreshAllWidgets(applicationContext)
            }
        }
    }

    private fun updateSpotifyMoodDialUi() {
        val pure = SpotifyPrefsStore.isPureExplorer(this)
        stylePill(btnDiscoveryPure, pure)
        stylePill(btnDiscoveryBalanced, !pure)
        val playerPref = SpotifyPrefsStore.getPlayerPref(this)
        stylePill(btnPlayerAuto, playerPref == MoodPlayerPref.AUTO)
        stylePill(btnPlayerSpotify, playerPref == MoodPlayerPref.SPOTIFY)
        stylePill(btnPlayerYtMusic, playerPref == MoodPlayerPref.YT_MUSIC)
        val connected = SpotifyPrefsStore.isConnected(this)
        val name = SpotifyPrefsStore.getDisplayName(this)
        val lastDna = SpotifyPrefsStore.getLastDnaLabel(this)
        val gems = SpotifyPrefsStore.getDiscoveredGemsCount(this)
        val btCount = SpotifyPrefsStore.getAutoPlayBtDevices(this).size
        btnBtAutoPlayDevices.text = if (btCount > 0) "Buds/Car ($btCount)" else "Buds / Car Auto"
        val carMood = MoodPreset.fromId(SpotifyPrefsStore.getCarDefaultMoodId(this))
        val budsMood = MoodPreset.fromId(SpotifyPrefsStore.getBudsDefaultMoodId(this))
        btnCarDefaultMood.text = "Car: ${carMood.shortLabel}"
        btnBudsDefaultMood.text = "Buds: ${budsMood.shortLabel}"
        val sleepRem = SleepFadeController.getRemainingMinutes(this)
        val sleepDef = SpotifyPrefsStore.getSleepDefaultMinutes(this)
        btnSleepFadeConfig.text = if (sleepRem > 0) "☾ Sleep (${sleepRem}m)" else "☾ Sleep (${sleepDef}m)"
        val gemsTag = if (gems > 0) " · $gems gems discovered" else ""
        if (connected) {
            val base = if (name.isNotBlank()) "Connected as $name" else "Connected"
            txtSpotifyStatus.text = if (lastDna.isNotBlank()) {
                "$base$gemsTag · $lastDna"
            } else {
                "$base$gemsTag · Ready for Widget & Quick Tile"
            }
            btnSpotifyConnect.text = "Test Spotify"
        } else {
            txtSpotifyStatus.text = "Paste your Spotify Client ID, add beatwall://spotify-callback in Spotify Dashboard, and tap Connect & Test."
            btnSpotifyConnect.text = "Connect"
        }
    }

    private fun showDeviceDefaultMoodPicker(isCar: Boolean) {
        val presets = listOf(
            MoodPreset.AUTO_PILOT,
            MoodPreset.ENERGETIC,
            MoodPreset.DJ_EDM,
            MoodPreset.UNPLUGGED,
            MoodPreset.HINDI,
            MoodPreset.ODIA,
            MoodPreset.SAMBALPURI,
            MoodPreset.SOUTH_FOLK,
            MoodPreset.ENGLISH,
            MoodPreset.GOLD_2000S,
            MoodPreset.SACRED,
            MoodPreset.SHAKTI_TANDAV,
            MoodPreset.VEDIC_MANTRAS,
            MoodPreset.CLASSICAL,
            MoodPreset.SOOTHING,
            MoodPreset.MONSOON_DRIVE,
            MoodPreset.MASHUPS
        )
        val currentId = if (isCar) SpotifyPrefsStore.getCarDefaultMoodId(this) else SpotifyPrefsStore.getBudsDefaultMoodId(this)
        val labels = presets.map { it.shortLabel }.toTypedArray()
        val checkedIdx = presets.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
        val title = if (isCar) "Car / Android Auto Default Mood" else "Buds / Headphones Default Mood"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                val chosen = presets[which]
                if (isCar) SpotifyPrefsStore.setCarDefaultMoodId(this, chosen.id)
                else SpotifyPrefsStore.setBudsDefaultMoodId(this, chosen.id)
                updateSpotifyMoodDialUi()
                Toast.makeText(this, "${if (isCar) "Car" else "Buds"} default: ${chosen.shortLabel}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSleepFadePicker() {
        val rem = SleepFadeController.getRemainingMinutes(this)
        val options = arrayOf("Off / Cancel Timer", "15 minutes", "30 minutes", "45 minutes", "60 minutes")
        val title = if (rem > 0) "Sleep Fade ($rem min remaining)" else "Gentle Sleep Fade Timer"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> SleepFadeController.cancel(this, showToast = true)
                    1 -> SleepFadeController.start(this, 15)
                    2 -> SleepFadeController.start(this, 30)
                    3 -> SleepFadeController.start(this, 45)
                    4 -> SleepFadeController.start(this, 60)
                }
                updateSpotifyMoodDialUi()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSensoryExtrasDialog() {
        val cfg = AuraPreferences.load(this)
        val labels = arrayOf(
            "Beat-Reactive Weather & Lightning",
            "Genre-Matched Living Biomes",
            "Beat-Locked OLED Edge Halo",
            "Smart Negative-Space Lyrics",
            "Phonetic Devanagari / Odia Subtitles",
            "Beat-Aware Micro-Haptics",
            "Circadian Wind-Down Bridge (10 PM+)"
        )
        val keys = arrayOf(
            AuraPreferences.KEY_AURA_BEAT_WEATHER,
            AuraPreferences.KEY_AURA_GENRE_WORLD,
            AuraPreferences.KEY_AURA_EDGE_HALO,
            AuraPreferences.KEY_AURA_NEG_SPACE_LYRICS,
            AuraPreferences.KEY_AURA_PHONETIC_ROMAN,
            AuraPreferences.KEY_AURA_BEAT_HAPTICS,
            AuraPreferences.KEY_AURA_WINDDOWN
        )
        val checked = booleanArrayOf(
            cfg.beatReactiveWeather,
            cfg.genreMatchedWorld,
            cfg.edgeHaloEnabled,
            cfg.smartNegativeSpaceLyrics,
            cfg.phoneticRomanization,
            cfg.beatHaptics,
            cfg.circadianWindDown
        )
        AlertDialog.Builder(this)
            .setTitle("Visual, Beat & Lyrics FX")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
                AuraPreferences.setBool(this, keys[which], isChecked)
            }
            .setNeutralButton("Lyric Design…") { _, _ ->
                showLyricStyleDialog()
            }
            .setNegativeButton("Audio-Art Stage…") { _, _ ->
                showNonLyricStageDialog()
            }
            .setPositiveButton("Done") { _, _ ->
                Toast.makeText(this, "BeatWall FX preferences saved", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showNonLyricStageDialog() {
        val cfg = AuraPreferences.load(this)
        val stages = NonLyricStageStyle.values()
        val titles = stages.map { it.title }.toTypedArray()
        val currentIdx = stages.indexOf(cfg.nonLyricStageStyle).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Non-Lyrics Audio-Art Stage (14 Worlds)")
            .setSingleChoiceItems(titles, currentIdx) { dialog, which ->
                val chosen = stages[which]
                AuraPreferences.setNonLyricStageStyle(this, chosen)
                Toast.makeText(this, "Audio-Art Stage: ${chosen.title}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showLyricStyleDialog() {
        val cfg = AuraPreferences.load(this)
        val styles = LyricStylePref.values()
        val titles = styles.map { it.title }.toTypedArray()
        val currentIdx = styles.indexOf(cfg.lyricStylePref).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Lyric Design Showcase (24 Styles)")
            .setSingleChoiceItems(titles, currentIdx) { dialog, which ->
                val chosen = styles[which]
                AuraPreferences.setLyricStylePref(this, chosen)
                Toast.makeText(this, "Lyric Design: ${chosen.title}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showDjBrainDialog() {
        val lovedCount = SpotifyPrefsStore.getLovedArtistWeights(this).size
        val moodArtistCount = SpotifyPrefsStore.getTotalMoodArtistsCount(this)
        val bannedCount = SpotifyPrefsStore.getBannedTracksCount(this)
        val cooldownCount = SpotifyPrefsStore.getCooledDownArtists(this).size
        val mutedCount = SpotifyPrefsStore.getMutedArtists(this).size
        val (curLabel, curItems) = SpotifyMoodEngine.getActiveQueueSnapshot(this)
        val summary = buildString {
            if (curItems.isNotEmpty()) {
                appendLine("• Active Mix: $curLabel (${curItems.size} tracks)")
            }
            appendLine("• Loved Artists (Global): $lovedCount")
            appendLine("• Genre-Locked Artists: $moodArtistCount")
            appendLine("• 60-Day Banned Tracks: $bannedCount")
            appendLine("• 30-Day Fast-Skip Cooldowns: $cooldownCount")
            append("• Muted Artists: $mutedCount")
        }
        AlertDialog.Builder(this)
            .setTitle("BeatWall DJ Brain & Taste DNA")
            .setMessage(summary)
            .setPositiveButton("Save Mix to Spotify") { _, _ ->
                Toast.makeText(this, "Saving current mix to Spotify...", Toast.LENGTH_SHORT).show()
                moodUiScope.launch {
                    try {
                        val res = SpotifyMoodEngine.saveCurrentPlaylistSnapshot(applicationContext)
                        Toast.makeText(this@MainActivity, res.message, Toast.LENGTH_LONG).show()
                    } catch (_: Throwable) {
                        Toast.makeText(this@MainActivity, "Could not save playlist right now", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNeutralButton("Reset Skipped / DNA") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("Reset DJ Signals")
                    .setItems(arrayOf("Reset Skipped & Banned", "Clear Taste DNA")) { _, which ->
                        if (which == 0) {
                            SpotifyPrefsStore.clearAllNegativeSignals(this)
                            Toast.makeText(this, "Cleared banned tracks, muted artists & skip cooldowns", Toast.LENGTH_SHORT).show()
                        } else {
                            SpotifyPrefsStore.clearTasteDna(this)
                            Toast.makeText(this, "Taste DNA reset — DJ will re-learn fresh", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setNegativeButton("Done", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun showBluetoothDevicePicker() {
        val btMgr = getSystemService(BluetoothManager::class.java)
        val bonded = try {
            btMgr?.adapter?.bondedDevices?.mapNotNull { it.name?.trim()?.takeIf { n -> n.isNotBlank() } }
                ?.distinct()
                ?.sorted()
                ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
        if (bonded.isEmpty()) {
            Toast.makeText(this, "No paired Bluetooth devices found (pair Buds/Car first)", Toast.LENGTH_LONG).show()
            return
        }
        val saved = SpotifyPrefsStore.getAutoPlayBtDevices(this)
        val aaLabel = "Android Auto (Auto-Play on Connect)"
        val revLabel = "Car Reverse / Voice Auto-Resume"
        val upNextLabel = "True 'Up Next' Queue (Hide Played)"
        val highEnergyLabel = "High-Energy Bias (No Slow in Day/Work)"
        val namesArr = (listOf(aaLabel, revLabel, upNextLabel, highEnergyLabel) + bonded).toTypedArray()
        val checked = BooleanArray(namesArr.size) { i ->
            when (i) {
                0 -> SpotifyPrefsStore.isAndroidAutoAutoPlayEnabled(this)
                1 -> SpotifyPrefsStore.isAndroidAutoReverseResumeEnabled(this)
                2 -> SpotifyPrefsStore.isHidePlayedQueueEnabled(this)
                3 -> SpotifyPrefsStore.isHighEnergyBiasEnabled(this)
                else -> saved.contains(namesArr[i])
            }
        }
        AlertDialog.Builder(this)
            .setTitle("BeatFlow on Connect (Buds / Car)")
            .setMultiChoiceItems(namesArr, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Save") { _, _ ->
                SpotifyPrefsStore.setAndroidAutoAutoPlayEnabled(this, checked[0])
                SpotifyPrefsStore.setAndroidAutoReverseResumeEnabled(this, checked[1])
                SpotifyPrefsStore.setHidePlayedQueueEnabled(this, checked[2])
                val prevHighEnergy = SpotifyPrefsStore.isHighEnergyBiasEnabled(this)
                SpotifyPrefsStore.setHighEnergyBiasEnabled(this, checked[3])
                if (prevHighEnergy != checked[3]) {
                    SpotifyMoodEngine.invalidatePreWarmCache(applicationContext)
                }
                val picked = HashSet<String>()
                for (i in 4 until namesArr.size) {
                    if (checked[i]) picked.add(namesArr[i])
                }
                SpotifyPrefsStore.setAutoPlayBtDevices(this, picked)
                updateSpotifyMoodDialUi()
                val labels = ArrayList<String>()
                if (checked[0]) labels.add("Android Auto")
                labels.addAll(picked)
                val msg = if (labels.isEmpty()) {
                    "Car & Bluetooth BeatFlow turned off"
                } else {
                    "BeatFlow armed for ${labels.joinToString(", ")}"
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun handleSpotifyIntentIfPresent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "beatwall" && data.host == "spotify-callback") {
            txtSpotifyStatus.text = "Completing Spotify PKCE sign-in..."
            moodUiScope.launch {
                val res = SpotifyAuthManager.handleCallbackUri(applicationContext, data)
                res.onSuccess { name ->
                    Toast.makeText(this@MainActivity, "Spotify connected: $name", Toast.LENGTH_LONG).show()
                    updateSpotifyMoodDialUi()
                    MoodDialWidgetProvider.refreshAllWidgets(applicationContext)
                }.onFailure { err ->
                    txtSpotifyStatus.text = "Sign-in failed: ${err.message}"
                    Toast.makeText(this@MainActivity, "Spotify login failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        MediaSessionTracker.getInstance(applicationContext).addListener(this)
        val vault = PhotoVaultManager.getInstance(applicationContext)
        vault.addListener(this)
        if (vault.getStats().totalReady < 10) {
            vault.triggerSync(force = false)
        }
        updateModeUi()
        updatePreviewButtons()
        refreshUi()
        refreshSkyCard()
        refreshGalleryCard()
        SpotifyMoodEngine.scheduleBackgroundPreWarm(this, delayMs = 2500L)
        MoodDialWidgetProvider.refreshAllWidgets(applicationContext)
        updateBeatAudioUi()
        updateScriptPills()
        updateSmartSenseUi()
        updateWeeklyPulseUi()
    }

    private fun updateBeatAudioUi() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            txtBeatAudioStatus.text = "Active on Phone & Headphones · Auto-Alexa fallback"
            btnEnableBeatAudio.text = "Active"
            btnEnableBeatAudio.alpha = 0.65f
        } else {
            txtBeatAudioStatus.text = "Organic mode · Tap Enable for real-time beat sync"
            btnEnableBeatAudio.text = "Enable"
            btnEnableBeatAudio.alpha = 1.0f
        }
    }

    private fun updateScriptPills() {
        val pref = GalleryPreferences.getLyricScriptPref(this)
        stylePill(btnScriptAuto, pref == LyricScriptPref.AUTO)
        stylePill(btnScriptRomanized, pref == LyricScriptPref.ROMANIZED)
        stylePill(btnScriptNative, pref == LyricScriptPref.NATIVE)
    }

    private fun updateSmartSenseUi() {
        val on = GalleryPreferences.getSmartSenseEnabled(this)
        btnToggleSmartSense.text = if (on) "On" else "Off"
        stylePill(btnToggleSmartSense, on)
        val healthStrip = "${BeatWallHealthSnapshot.thermalTierLabel} · Vault: ${PhotoVaultManager.getInstance(this).getSyncNetworkSummary()} · Style: ${BeatWallHealthSnapshot.activeLyricStyleLabel}"
        txtSmartSenseStatus.text = if (on) {
            "Midnight Velvet · 3D Tilt · OLED Safe\n$healthStrip"
        } else {
            "Paused · Tap On to restore Smart Sense\n$healthStrip"
        }
    }

    private fun updateWeeklyPulseUi() {
        val p = ListeningPulseStore.getWeeklySummary(this)
        val savedCount = ListeningPulseStore.getSavedLyrics(this).size
        if (p.trackCount == 0) {
            txtWeeklyPulse.text = if (savedCount > 0) {
                "$savedCount saved lyric line${if (savedCount == 1) "" else "s"} · Play music to build your 7-day recap."
            } else {
                "Play songs on Spotify, YT Music, or NotebookLM to build your private weekly recap."
            }
            return
        }
        val hrs = p.totalMinutes / 60
        val mins = p.totalMinutes % 60
        val durText = if (hrs > 0) "${hrs}h ${mins}m" else "${mins}m"
        val parts = mutableListOf<String>()
        if (p.spotifyCount > 0) parts.add("Spotify ${p.spotifyCount}")
        if (p.ytMusicCount > 0) parts.add("YT Music ${p.ytMusicCount}")
        if (p.classicalCount > 0) parts.add("Classical ${p.classicalCount}")
        if (p.notebookLmCount > 0) parts.add("NotebookLM ${p.notebookLmCount}")
        val splitLine = if (parts.isNotEmpty()) " · ${parts.joinToString(" · ")}" else ""
        val savedPart = if (savedCount > 0) " · $savedCount saved" else ""
        txtWeeklyPulse.text = "${p.trackCount} plays ($durText) · Top: ${p.topArtist}$splitLine$savedPart"
    }

    override fun onPause() {
        MediaSessionTracker.getInstance(applicationContext).removeListener(this)
        PhotoVaultManager.getInstance(applicationContext).removeListener(this)
        super.onPause()
    }

    override fun onVaultUpdated() {
        runOnUiThread { refreshGalleryCard() }
    }

    override fun onDestroy() {
        moodUiScope.cancel()
        if (!isChangingConfigurations) {
            LocationStore.setPreviewMinute(this, -1)
        }
        super.onDestroy()
    }

    override fun onTrackStateChanged(state: ActiveTrackState?) {
        runOnUiThread { updateNowPlayingCard(state) }
    }

    private fun updateModeUi() {
        val isAura = AuraPreferences.load(this).mode == WallpaperMode.AURA
        sectionAura.visibility = if (isAura) View.VISIBLE else View.GONE
        sectionBiomes.visibility = if (isAura) View.GONE else View.VISIBLE

        val activeBg = ColorStateList.valueOf(0xFFF5F5F7.toInt())
        val idleBg = ColorStateList.valueOf(Color.TRANSPARENT)
        btnModeAura.backgroundTintList = if (isAura) activeBg else idleBg
        btnModeAura.setTextColor(if (isAura) 0xFF000000.toInt() else 0xFF8E8E93.toInt())
        btnModeBiomes.backgroundTintList = if (!isAura) activeBg else idleBg
        btnModeBiomes.setTextColor(if (!isAura) 0xFF000000.toInt() else 0xFF8E8E93.toInt())
        refreshGalleryCard()
    }

    private fun stylePill(btn: Button, active: Boolean) {
        btn.backgroundTintList = ColorStateList.valueOf(if (active) 0xFFF5F5F7.toInt() else 0xFF1C1C1E.toInt())
        btn.setTextColor(if (active) 0xFF000000.toInt() else 0xFF8E8E93.toInt())
    }

    private fun refreshSourcePills() {
        val c = GalleryPreferences.load(this)
        stylePill(btnSrcBing, c.srcBing)
        stylePill(btnSrcSpotlight, c.srcSpotlight)
        stylePill(btnSrcWikimedia, c.srcWikimedia)
        stylePill(btnSrcNasa, c.srcNasa)
        stylePill(btnSrcUnsplash, c.srcUnsplash)
        stylePill(btnSrcPixabay, c.srcPixabay)
        stylePill(btnSrcEarthView, c.srcEarthView)
        stylePill(btnSrcReddit, c.srcRedditPhoto)
        stylePill(btnSrcEsa, c.srcEsaWebb)
        stylePill(btnSrcMuseums, c.srcMuseums)
        stylePill(btnSrcSmithsonian, c.srcSmithsonian)
        stylePill(btnNightDark, c.nightDarkMode)
        btnNightDark.text = if (c.nightDarkMode) "Dark photos at night · On" else "Dark photos at night · Off"

        stylePill(btnWeatherLockHome, c.weatherPlacement == WeatherPlacement.LOCK_AND_HOME)
        stylePill(btnWeatherLockOnly, c.weatherPlacement == WeatherPlacement.LOCK_ONLY)
        stylePill(btnWeatherOff, c.weatherPlacement == WeatherPlacement.OFF)

        stylePill(btnIntensitySubtle, c.weatherIntensity == WeatherIntensity.SUBTLE)
        stylePill(btnIntensityNormal, c.weatherIntensity == WeatherIntensity.NORMAL)
        stylePill(btnIntensityVivid, c.weatherIntensity == WeatherIntensity.VIVID)

        btnWeatherPreview.text = "Atmosphere: ${c.weatherPreview.label} ▾"
        val loc = LocationStore.load(this)
        val wx = WeatherClient.getCachedOrRefresh(this, loc.lat, loc.lon)
        txtWeatherLiveBadge.text = "${loc.cityName} · ${wx.tempC.roundToInt()}°C · ${wx.windKmh.roundToInt()} km/h"
    }

    private fun refreshGalleryCard() {
        val vault = PhotoVaultManager.getInstance(applicationContext)
        val stats = vault.getStats()
        txtGalleryStatus.text = if (stats.isSyncing) {
            "${stats.totalReady} ready · ${stats.lastStatus}"
        } else {
            "${stats.totalReady} ready · ${stats.unseenCount} new"
        }
        btnSyncGallery.isEnabled = !stats.isSyncing
        btnSyncGallery.text = if (stats.isSyncing) "Syncing..." else "Refresh"
        btnDownloadMore.isEnabled = !stats.isSyncing
        btnDownloadMore.alpha = if (stats.isSyncing) 0.4f else 1.0f

        val cur = vault.getCurrentMeta()
        if (cur != null) {
            txtWallpaperSource.text = "${cur.source.uppercase(Locale.US)} · ${cur.timeBucket}"
            txtWallpaperTitle.text = cur.title
            btnFavPhoto.text = if (cur.isFavorite) "Saved ✓" else "Save"
            val file = vault.getFileForMeta(cur)
            if (file.exists()) {
                galleryThumbJob?.cancel()
                galleryThumbJob = moodUiScope.launch {
                    val thumb = withContext(Dispatchers.IO) {
                        try {
                            val opts = BitmapFactory.Options().apply { inSampleSize = 3 }
                            BitmapFactory.decodeFile(file.absolutePath, opts)
                        } catch (_: Throwable) { null }
                    }
                    if (thumb != null && !isDestroyed && !isFinishing) {
                        imgCurrentWallpaper.setImageBitmap(thumb)
                    }
                }
            }
        } else {
            txtWallpaperSource.text = "GALLERY"
            txtWallpaperTitle.text = if (stats.isSyncing) "Fetching crisp photography..." else "Tap Refresh to load photos"
            btnFavPhoto.text = "Save"
        }
    }

    private fun refreshUi() {
        val notifOk = MediaListenerService.isEnabled(this)
        cardNotif.visibility = if (notifOk) View.GONE else View.VISIBLE

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val battOk = pm.isIgnoringBatteryOptimizations(packageName)
        cardBattery.visibility = if (battOk) View.GONE else View.VISIBLE

        val wm = WallpaperManager.getInstance(this)
        val isActiveWall = wm.wallpaperInfo?.packageName == packageName
        btnSetWallpaper.text = if (isActiveWall) "Live Wallpaper Active ✓" else "Set Live Wallpaper"
        btnSetWallpaper.alpha = if (isActiveWall) 0.85f else 1.0f

        cardNowPlaying.visibility = if (notifOk && battOk) View.VISIBLE else View.GONE
    }

    private fun updatePreviewButtons() {
        val prevMin = LocationStore.getPreviewMinute(this)
        btnPickTime.text = if (prevMin >= 0) {
            val h24 = prevMin / 60
            val m = prevMin % 60
            val amPm = if (h24 >= 12) "PM" else "AM"
            val h12 = when {
                h24 == 0 -> 12
                h24 > 12 -> h24 - 12
                else -> h24
            }
            String.format(Locale.getDefault(), "Preview: %d:%02d %s ▾", h12, m, amPm)
        } else {
            "Time: Live ▾"
        }
        val biomes = WorldBiome.values()
        val savedDay = LocationStore.getPreviewDayOfYear(this)
        btnWorldDropdown.text = if (savedDay in 1..biomes.size) {
            "World: ${savedDay}. ${biomes[savedDay - 1].title} ▾"
        } else {
            "World: Today (Live) ▾"
        }
    }

    private fun refreshSkyCard() {
        val loc = LocationStore.load(this)
        val prevMin = LocationStore.getPreviewMinute(this)
        val targetMs = if (prevMin >= 0) {
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, prevMin / 60)
                set(Calendar.MINUTE, prevMin % 60)
            }.timeInMillis
        } else {
            System.currentTimeMillis()
        }
        val snap = SkyAstronomy.compute(targetMs, loc.lat, loc.lon)
        val weather = WeatherClient.getCachedOrRefresh(this, loc.lat, loc.lon)
        txtLocationCity.text = if (prevMin >= 0) {
            val tStr = SkyAstronomy.formatDecimalHour(prevMin / 60.0)
            "${loc.cityName} (Preview $tStr)"
        } else {
            loc.cityName
        }
        val rise = SkyAstronomy.formatDecimalHour(snap.sunriseLocalHours)
        val set = SkyAstronomy.formatDecimalHour(snap.sunsetLocalHours)
        val moonPct = (snap.moonIllumination * 100f).roundToInt()
        val sunAlt = snap.sunAltDeg.roundToInt()
        val wTag = weather.sky.name.lowercase().replaceFirstChar { it.uppercase() }
        txtSkyMetrics.text = "$wTag (${weather.windKmh.roundToInt()} km/h) • Sun $sunAlt° • Rise $rise • Set $set • Moon $moonPct%"

        val alm = SkyAstronomy.computeAlmanac(targetMs, loc.lat, loc.lon)
        txtAlmanacBody.text = buildString {
            append("SUN & TWILIGHT\n")
            append("• Sunrise ${alm.sunrise}  •  Solar Noon ${alm.solarNoon}  •  Sunset ${alm.sunset}\n")
            append("• Daylight ${alm.dayLength} (${alm.dinamanaGhati})  •  Max Elev ${alm.maxSunAltDeg.roundToInt()}°\n")
            append("• Golden Hour: ${alm.sunrise}–${alm.goldenMorningEnd} & ${alm.goldenEveningStart}–${alm.sunset}\n")
            append("• Twilight: Civil ${alm.civilDawn} / ${alm.civilDusk}  •  Astro ${alm.astroDawn} / ${alm.astroDusk}\n\n")
            append("MOON & LIBRATION\n")
            append("• ${alm.moonPhaseName} (${alm.moonIllumPct}%)  •  Dist ${alm.moonDistKm} km\n")
            append("• Libration: Lon ${"%.1f".format(alm.librationLonDeg)}°, Lat ${"%.1f".format(alm.librationLatDeg)}°\n\n")
            append("ODIA PANCHANGAM & NITYA KARMA\n")
            append("• Tithi: ${alm.tithiName}  •  Nakshatra: ${alm.nakshatraName}\n")
            append("• Yoga: ${alm.yogaName}  •  Karana: ${alm.karanaName}\n")
            append("• Rashi: Sun ${alm.sunRashi}  •  Moon ${alm.moonRashi}\n")
            append("• Brahma Muhurta: ${alm.brahmaMuhurta}  •  Abhijit: ${alm.abhijitMuhurta}\n")
            append("• Sandhya: Pratah ${alm.pratahSandhya} • Madhyahna ${alm.madhyahnaSandhya} • Sayam ${alm.sayamSandhya}\n")
            append("• Rahu ${alm.rahuKalam}  •  Yama ${alm.yamaganda}  •  Gulika ${alm.gulikaKalam}")
        }
    }

    @Suppress("MissingPermission")
    private fun detectCoarseLocation() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
        if (loc == null) {
            Toast.makeText(this, "Could not read cached city; enter city manually", Toast.LENGTH_SHORT).show()
            return
        }
        val appCtx = applicationContext
        thread {
            var label = "%.2f°, %.2f°".format(loc.latitude, loc.longitude)
            try {
                @Suppress("DEPRECATION")
                val list = Geocoder(appCtx, Locale.getDefault()).getFromLocation(loc.latitude, loc.longitude, 1)
                val addr = list?.firstOrNull()
                if (addr != null) {
                    val city = addr.locality ?: addr.subAdminArea ?: addr.adminArea
                    val state = addr.adminArea
                    label = listOfNotNull(city, state).distinct().joinToString(", ").ifBlank { label }
                }
            } catch (_: Exception) {
            }
            LocationStore.save(appCtx, loc.latitude, loc.longitude, label)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                refreshSkyCard()
                Toast.makeText(this, "Sky updated for $label", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun geocodeCityName(query: String) {
        val appCtx = applicationContext
        thread {
            try {
                @Suppress("DEPRECATION")
                val list = Geocoder(appCtx, Locale.getDefault()).getFromLocationName(query, 1)
                val addr = list?.firstOrNull()
                if (addr != null) {
                    val city = addr.locality ?: addr.subAdminArea ?: addr.featureName ?: query
                    val state = addr.adminArea
                    val label = listOfNotNull(city, state).distinct().joinToString(", ").ifBlank { query }
                    LocationStore.save(appCtx, addr.latitude, addr.longitude, label)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        edtCityInput.setText("")
                        refreshSkyCard()
                        Toast.makeText(this, "Sky updated for $label", Toast.LENGTH_SHORT).show()
                    }
                    return@thread
                }
            } catch (_: Exception) {
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                Toast.makeText(this, "City not found; check spelling or internet", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateNowPlayingCard(state: ActiveTrackState?) {
        if (state == null) {
            txtCurrentTitle.text = "Ready"
            txtCurrentArtist.text = "Play Spotify, YT Music, or NotebookLM"
            txtActiveDot.text = "● Connected"
            imgCurrentCover.setImageResource(R.mipmap.ic_launcher_round)
            return
        }
        txtCurrentTitle.text = state.title
        txtCurrentArtist.text = state.artist.ifBlank { "BeatWall" }
        txtActiveDot.text = if (state.isPlaying) "● Playing" else "● Paused"
        val cover = state.processedArt?.coverArt
        if (cover != null) {
            imgCurrentCover.setImageBitmap(cover)
        } else {
            imgCurrentCover.setImageResource(R.mipmap.ic_launcher_round)
        }
    }
}
