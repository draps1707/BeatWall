package com.beatwall.lyrics

import android.Manifest
import android.app.TimePickerDialog
import android.app.WallpaperManager
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.widget.CheckBox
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
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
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

    // Infinite 4K Gallery controls
    private lateinit var txtGalleryStatus: TextView
    private lateinit var imgCurrentWallpaper: ImageView
    private lateinit var txtWallpaperSource: TextView
    private lateinit var txtWallpaperTitle: TextView
    private lateinit var btnFavPhoto: Button
    private lateinit var btnBanPhoto: Button
    private lateinit var btnNextPhoto: Button
    private lateinit var btnSyncGallery: Button
    private lateinit var chkSrcBing: CheckBox
    private lateinit var chkSrcSpotlight: CheckBox
    private lateinit var chkSrcWallhaven: CheckBox
    private lateinit var chkSrcNasa: CheckBox
    private lateinit var chkSrcUnsplash: CheckBox
    private lateinit var chkSrcPixabay: CheckBox
    private lateinit var chkNightDark: CheckBox
    private lateinit var txtApiKeysHeader: TextView
    private lateinit var boxApiKeysBody: View
    private lateinit var edtUnsplashKey: EditText
    private lateinit var edtNasaKey: EditText
    private lateinit var edtPixabayKey: EditText
    private lateinit var btnSaveKeys: Button
    private lateinit var btnTestKeys: Button
    private lateinit var txtKeyTestResult: TextView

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



    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

        txtGalleryStatus = findViewById(R.id.txtGalleryStatus)
        imgCurrentWallpaper = findViewById(R.id.imgCurrentWallpaper)
        txtWallpaperSource = findViewById(R.id.txtWallpaperSource)
        txtWallpaperTitle = findViewById(R.id.txtWallpaperTitle)
        btnFavPhoto = findViewById(R.id.btnFavPhoto)
        btnBanPhoto = findViewById(R.id.btnBanPhoto)
        btnNextPhoto = findViewById(R.id.btnNextPhoto)
        btnSyncGallery = findViewById(R.id.btnSyncGallery)
        chkSrcBing = findViewById(R.id.chkSrcBing)
        chkSrcSpotlight = findViewById(R.id.chkSrcSpotlight)
        chkSrcWallhaven = findViewById(R.id.chkSrcWallhaven)
        chkSrcNasa = findViewById(R.id.chkSrcNasa)
        chkSrcUnsplash = findViewById(R.id.chkSrcUnsplash)
        chkSrcPixabay = findViewById(R.id.chkSrcPixabay)
        chkNightDark = findViewById(R.id.chkNightDark)
        txtApiKeysHeader = findViewById(R.id.txtApiKeysHeader)
        boxApiKeysBody = findViewById(R.id.boxApiKeysBody)
        edtUnsplashKey = findViewById(R.id.edtUnsplashKey)
        edtNasaKey = findViewById(R.id.edtNasaKey)
        edtPixabayKey = findViewById(R.id.edtPixabayKey)
        btnSaveKeys = findViewById(R.id.btnSaveKeys)
        btnTestKeys = findViewById(R.id.btnTestKeys)
        txtKeyTestResult = findViewById(R.id.txtKeyTestResult)

        // Cancel any legacy overnight cosmic sync jobs and reclaim cached video/still GB automatically
        cleanupLegacyCosmicData()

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

        // Infinite 4K Gallery controls
        val vault = PhotoVaultManager.getInstance(applicationContext)
        val gCfg = GalleryPreferences.load(this)
        chkSrcBing.isChecked = gCfg.srcBing
        chkSrcSpotlight.isChecked = gCfg.srcSpotlight
        chkSrcWallhaven.isChecked = gCfg.srcWallhaven
        chkSrcNasa.isChecked = gCfg.srcNasa
        chkSrcUnsplash.isChecked = gCfg.srcUnsplash
        chkSrcPixabay.isChecked = gCfg.srcPixabay
        chkNightDark.isChecked = gCfg.nightDarkMode
        edtUnsplashKey.setText(gCfg.unsplashKey)
        edtNasaKey.setText(gCfg.nasaKey)
        edtPixabayKey.setText(gCfg.pixabayKey)

        chkSrcBing.setOnCheckedChangeListener { _, isChecked -> GalleryPreferences.setBool(this, GalleryPreferences.KEY_SRC_BING, isChecked) }
        chkSrcSpotlight.setOnCheckedChangeListener { _, isChecked -> GalleryPreferences.setBool(this, GalleryPreferences.KEY_SRC_SPOTLIGHT, isChecked) }
        chkSrcWallhaven.setOnCheckedChangeListener { _, isChecked -> GalleryPreferences.setBool(this, GalleryPreferences.KEY_SRC_WALLHAVEN, isChecked) }
        chkSrcNasa.setOnCheckedChangeListener { _, isChecked -> GalleryPreferences.setBool(this, GalleryPreferences.KEY_SRC_NASA, isChecked) }
        chkSrcUnsplash.setOnCheckedChangeListener { _, isChecked -> GalleryPreferences.setBool(this, GalleryPreferences.KEY_SRC_UNSPLASH, isChecked) }
        chkSrcPixabay.setOnCheckedChangeListener { _, isChecked -> GalleryPreferences.setBool(this, GalleryPreferences.KEY_SRC_PIXABAY, isChecked) }
        chkNightDark.setOnCheckedChangeListener { _, isChecked -> GalleryPreferences.setBool(this, GalleryPreferences.KEY_NIGHT_DARK, isChecked) }

        findViewById<View>(R.id.cardApiKeys).setOnClickListener {
            val open = boxApiKeysBody.visibility == View.VISIBLE
            boxApiKeysBody.visibility = if (open) View.GONE else View.VISIBLE
            txtApiKeysHeader.text = if (open) {
                "Private API Keys (Unsplash • NASA • Pixabay) ▾"
            } else {
                "Private API Keys (Unsplash • NASA • Pixabay) ▴"
            }
        }

        btnSaveKeys.setOnClickListener {
            GalleryPreferences.saveKeys(
                this,
                edtUnsplashKey.text.toString(),
                edtNasaKey.text.toString(),
                edtPixabayKey.text.toString()
            )
            Toast.makeText(this, "Keys saved locally — syncing fresh 4K photos...", Toast.LENGTH_SHORT).show()
            vault.triggerSync(force = true)
        }

        btnTestKeys.setOnClickListener {
            btnTestKeys.isEnabled = false
            txtKeyTestResult.text = "Testing API keys..."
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
            Toast.makeText(this, if (isFav) "Saved to Favorites" else "Removed from Favorites", Toast.LENGTH_SHORT).show()
            refreshGalleryCard()
        }

        btnBanPhoto.setOnClickListener {
            val cur = vault.getCurrentMeta() ?: return@setOnClickListener
            vault.banPhoto(cur.fileName)
            AuraPreferences.bumpShuffleSeed(this)
            Toast.makeText(this, "Photo banned & skipped", Toast.LENGTH_SHORT).show()
            refreshGalleryCard()
        }

        btnNextPhoto.setOnClickListener {
            AuraPreferences.bumpShuffleSeed(this)
        }

        btnSyncGallery.setOnClickListener {
            vault.triggerSync(force = true)
            refreshGalleryCard()
        }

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

        btnModeAura.setBackgroundColor(if (isAura) 0xFF38BDF8.toInt() else Color.TRANSPARENT)
        btnModeAura.setTextColor(if (isAura) 0xFF04060A.toInt() else 0xFFCBD5E1.toInt())
        btnModeBiomes.setBackgroundColor(if (!isAura) 0xFF38BDF8.toInt() else Color.TRANSPARENT)
        btnModeBiomes.setTextColor(if (!isAura) 0xFF04060A.toInt() else 0xFFCBD5E1.toInt())
        refreshGalleryCard()
    }

    private fun refreshGalleryCard() {
        val vault = PhotoVaultManager.getInstance(applicationContext)
        val stats = vault.getStats()
        txtGalleryStatus.text = if (stats.isSyncing) {
            "● ${stats.totalReady} Ready (${stats.unseenCount} Unseen) • ${stats.lastStatus}"
        } else {
            "● ${stats.totalReady} Ready • ${stats.unseenCount} Unseen • ${stats.favCount} Favs"
        }
        btnSyncGallery.isEnabled = !stats.isSyncing
        btnSyncGallery.text = if (stats.isSyncing) "Syncing Fresh 4K Photos..." else "Sync Fresh 4K Photos Now (Wi-Fi & Mobile Data)"

        val cur = vault.getCurrentMeta()
        if (cur != null) {
            val tone = if (cur.isDark) "Dark" else "Bright"
            txtWallpaperSource.text = "${cur.source.uppercase(Locale.US)} • $tone"
            txtWallpaperTitle.text = cur.title
            btnFavPhoto.text = if (cur.isFavorite) "♥ Saved" else "♡ Fav"
            val file = vault.getFileForMeta(cur)
            if (file.exists()) {
                thread(start = true) {
                    try {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                        val thumb = BitmapFactory.decodeFile(file.absolutePath, opts)
                        if (thumb != null) {
                            runOnUiThread { imgCurrentWallpaper.setImageBitmap(thumb) }
                        }
                    } catch (_: Throwable) {}
                }
            }
        } else {
            txtWallpaperSource.text = "INFINITE 4K VAULT"
            txtWallpaperTitle.text = if (stats.isSyncing) "Downloading your first crisp 4K photos..." else "Tap Sync to fetch crisp 4K photos"
            btnFavPhoto.text = "♡ Fav"
        }
    }

    private fun cleanupLegacyCosmicData() {
        try {
            val js = getSystemService(JOB_SCHEDULER_SERVICE) as? JobScheduler
            js?.cancel(15101)
            js?.cancel(15201)
        } catch (_: Throwable) {
        }
        thread(start = true) {
            val legacyDirs = arrayOf(
                "cosmic_cinema_v15",
                "observatory_v14_1",
                "observatory_v14",
                "observatory_v13",
                "nasa_cosmic"
            )
            for (name in legacyDirs) {
                try {
                    val f = File(applicationContext.filesDir, name)
                    if (f.exists()) f.deleteRecursively()
                } catch (_: Throwable) {
                }
            }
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
