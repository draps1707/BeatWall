package com.beatwall.lyrics

import android.Manifest
import android.app.TimePickerDialog
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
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
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), MediaSessionTracker.Listener {

    private lateinit var cardNotif: View
    private lateinit var cardBattery: View
    private lateinit var cardNowPlaying: View
    private lateinit var imgCurrentCover: ImageView
    private lateinit var txtCurrentTitle: TextView
    private lateinit var txtCurrentArtist: TextView
    private lateinit var txtActiveDot: TextView

    // Mode switcher & sections
    private lateinit var btnModeAura: Button
    private lateinit var btnModeCosmic: Button
    private lateinit var btnModeBiomes: Button
    private lateinit var sectionAura: View
    private lateinit var sectionCosmic: View
    private lateinit var sectionBiomes: View
    private lateinit var txtCosmicStatus: TextView
    private lateinit var btnRefreshNasa: Button
    private lateinit var btnClearVault: Button
    private lateinit var btnCosmicMixed: Button
    private lateinit var btnCosmicCinema: Button
    private lateinit var btnCosmicStills: Button
    private lateinit var txtVaultHeader: TextView
    private lateinit var txtVaultSubheader: TextView
    private lateinit var vaultListContainer: LinearLayout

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
        btnModeCosmic = findViewById(R.id.btnModeCosmic)
        btnModeBiomes = findViewById(R.id.btnModeBiomes)
        sectionAura = findViewById(R.id.sectionAura)
        sectionCosmic = findViewById(R.id.sectionCosmic)
        sectionBiomes = findViewById(R.id.sectionBiomes)
        txtCosmicStatus = findViewById(R.id.txtCosmicStatus)
        btnRefreshNasa = findViewById(R.id.btnRefreshNasa)
        btnClearVault = findViewById(R.id.btnClearVault)
        btnCosmicMixed = findViewById(R.id.btnCosmicMixed)
        btnCosmicCinema = findViewById(R.id.btnCosmicCinema)
        btnCosmicStills = findViewById(R.id.btnCosmicStills)
        txtVaultHeader = findViewById(R.id.txtVaultHeader)
        txtVaultSubheader = findViewById(R.id.txtVaultSubheader)
        vaultListContainer = findViewById(R.id.vaultListContainer)
        OvernightCosmicSyncJobService.schedule(this)
        findViewById<View>(R.id.cardCosmicVaultList).setOnClickListener {
            val open = vaultListContainer.visibility == View.VISIBLE
            vaultListContainer.visibility = if (open) View.GONE else View.VISIBLE
            txtVaultHeader.text = if (open) "Today's Cosmic Vault ▾" else "Today's Cosmic Vault ▴"
            if (!open) populateVaultList()
        }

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

        // Mode switcher: Luminous Aura | Cosmic Loop | Living Biomes
        btnModeAura.setOnClickListener {
            AuraPreferences.setWallpaperMode(this, WallpaperMode.AURA)
            updateModeUi()
        }
        btnModeCosmic.setOnClickListener {
            AuraPreferences.setWallpaperMode(this, WallpaperMode.COSMIC)
            updateModeUi()
            syncNasaStatus(forceLive = false)
        }
        btnCosmicMixed.setOnClickListener {
            AuraPreferences.setCosmicSubMode(this, CosmicSubMode.MIXED)
            updateModeUi()
        }
        btnCosmicCinema.setOnClickListener {
            AuraPreferences.setCosmicSubMode(this, CosmicSubMode.CINEMA)
            updateModeUi()
        }
        btnCosmicStills.setOnClickListener {
            AuraPreferences.setCosmicSubMode(this, CosmicSubMode.STILLS)
            updateModeUi()
        }
        btnRefreshNasa.setOnClickListener {
            val vidMgr = CosmicVideoVaultManager.getInstance(applicationContext)
            if (vidMgr.isSyncing()) {
                vidMgr.cancelSync()
                btnRefreshNasa.text = "Fill Today's Vault (Wi-Fi)"
                txtCosmicStatus.text = "● Stopping sync..."
            } else {
                syncNasaStatus(forceLive = true)
            }
        }
        btnClearVault.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear Cosmic Vault?")
                .setMessage("This frees all cached 4K space videos and 8K observatory stills. BeatWall will re-sync fresh media automatically on Wi-Fi.")
                .setPositiveButton("Clear") { _, _ ->
                    txtCosmicStatus.text = "● Clearing vault..."
                    NasaCosmicAssetManager.getInstance(applicationContext).clearVault {
                        CosmicVideoVaultManager.getInstance(applicationContext).clearVault {
                            runOnUiThread {
                                txtCosmicStatus.text = "● Vault cleared (0 MB / 10.0 GB)"
                                Toast.makeText(this, "Cosmic vault cleared", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        btnModeBiomes.setOnClickListener {
            AuraPreferences.setWallpaperMode(this, WallpaperMode.BIOMES)
            updateModeUi()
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
        updateModeUi()
        updatePreviewButtons()
        refreshUi()
        refreshSkyCard()
        if (AuraPreferences.load(this).mode == WallpaperMode.COSMIC) {
            syncNasaStatus(forceLive = false)
        }
    }

    override fun onPause() {
        MediaSessionTracker.getInstance(applicationContext).removeListener(this)
        super.onPause()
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
        val mode = AuraPreferences.load(this).mode
        val isAura = mode == WallpaperMode.AURA
        val isCosmic = mode == WallpaperMode.COSMIC
        val isBiomes = mode == WallpaperMode.BIOMES

        sectionAura.visibility = if (isAura) View.VISIBLE else View.GONE
        sectionCosmic.visibility = if (isCosmic) View.VISIBLE else View.GONE
        sectionBiomes.visibility = if (isBiomes) View.VISIBLE else View.GONE

        btnModeAura.setBackgroundColor(if (isAura) 0xFF38BDF8.toInt() else Color.TRANSPARENT)
        btnModeAura.setTextColor(if (isAura) 0xFF04060A.toInt() else 0xFFCBD5E1.toInt())
        btnModeCosmic.setBackgroundColor(if (isCosmic) 0xFFA78BFA.toInt() else Color.TRANSPARENT)
        btnModeCosmic.setTextColor(if (isCosmic) 0xFF04060A.toInt() else 0xFFCBD5E1.toInt())
        btnModeBiomes.setBackgroundColor(if (isBiomes) 0xFF38BDF8.toInt() else Color.TRANSPARENT)
        btnModeBiomes.setTextColor(if (isBiomes) 0xFF04060A.toInt() else 0xFFCBD5E1.toInt())

        val sub = AuraPreferences.load(this).cosmicSubMode
        btnCosmicMixed.setBackgroundColor(if (sub == CosmicSubMode.MIXED) 0xFFA78BFA.toInt() else Color.TRANSPARENT)
        btnCosmicMixed.setTextColor(if (sub == CosmicSubMode.MIXED) 0xFF04060A.toInt() else 0xFFCBD5E1.toInt())
        btnCosmicCinema.setBackgroundColor(if (sub == CosmicSubMode.CINEMA) 0xFFA78BFA.toInt() else Color.TRANSPARENT)
        btnCosmicCinema.setTextColor(if (sub == CosmicSubMode.CINEMA) 0xFF04060A.toInt() else 0xFFCBD5E1.toInt())
        btnCosmicStills.setBackgroundColor(if (sub == CosmicSubMode.STILLS) 0xFFA78BFA.toInt() else Color.TRANSPARENT)
        btnCosmicStills.setTextColor(if (sub == CosmicSubMode.STILLS) 0xFF04060A.toInt() else 0xFFCBD5E1.toInt())
    }

    private fun syncNasaStatus(forceLive: Boolean) {
        val stillMgr = NasaCosmicAssetManager.getInstance(applicationContext)
        val vidMgr = CosmicVideoVaultManager.getInstance(applicationContext)
        val updateLabel = {
            runOnUiThread {
                val vCount = vidMgr.cachedCount()
                val sCount = stillMgr.cachedCount()
                val totalBytes = vidMgr.totalSizeBytes() + stillMgr.totalCacheSizeBytes()
                val sizeStr = if (totalBytes >= 1024L * 1024L * 1024L) {
                    String.format(Locale.US, "%.2f GB", totalBytes / (1024f * 1024f * 1024f))
                } else {
                    String.format(Locale.US, "%.0f MB", totalBytes / (1024f * 1024f))
                }
                val liveMsg = vidMgr.liveStatusText()
                val syncing = vidMgr.isSyncing()
                btnRefreshNasa.text = if (syncing) "Stop Sync" else "Fill Today's Vault (Wi-Fi)"
                txtCosmicStatus.text = if (syncing && liveMsg.isNotBlank()) {
                    "● $liveMsg"
                } else {
                    val wifiTag = if (vidMgr.isOnUnmeteredWifi()) "Overnight Wi-Fi Ready" else "Waiting for Wi-Fi"
                    "● $vCount Videos + $sCount Stills ($sizeStr / 15.0 GB) • $wifiTag"
                }
                txtVaultSubheader.text = "${vidMgr.lastSyncSummary()}\n${OvernightCosmicSyncJobService.nextScheduledLabel(this)} • Tap any film"
                if (vaultListContainer.visibility == View.VISIBLE) {
                    populateVaultList()
                }
            }
        }
        updateLabel()
        stillMgr.ensureSyncedAsync(forceLiveRefresh = forceLive, onProgress = updateLabel)
        if (forceLive) {
            vidMgr.triggerManualDayFillAsync(onProgress = updateLabel)
        } else {
            vidMgr.ensureStarterIfEmptyAsync(onProgress = updateLabel)
        }
    }

    private fun populateVaultList() {
        val vidMgr = CosmicVideoVaultManager.getInstance(applicationContext)
        val items = vidMgr.listVideosSorted()
        vaultListContainer.removeAllViews()
        if (items.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "No 4K space films downloaded yet. Tap 'Fill Today's Vault (Wi-Fi)' above or plug in overnight on Wi-Fi."
                setTextColor(0xFF94A3B8.toInt())
                textSize = 12f
                setPadding(0, 6, 0, 6)
            }
            vaultListContainer.addView(emptyTv)
            return
        }
        for (m in items) {
            val resTag = if (maxOf(m.width, m.height) >= 2160) "4K" else "HD"
            val sec = (m.durationMs / 1000L).coerceAtLeast(1L)
            val durStr = String.format(Locale.US, "%d:%02d", sec / 60L, sec % 60L)
            val sizeMb = String.format(Locale.US, "%.0f MB", m.sizeBytes / (1024f * 1024f))
            val star = if (m.pinned) "★ " else "○ "
            val row = TextView(this).apply {
                text = "$star${m.title}\n    $resTag • $durStr • $sizeMb"
                setTextColor(if (m.pinned) 0xFFFDE68A.toInt() else 0xFFE2E8F0.toInt())
                textSize = 13f
                setPadding(8, 12, 8, 12)
                setOnClickListener {
                    val pinLabel = if (m.pinned) "Unpin (Allow Nightly Purge)" else "★ Keep Forever (Protect from Purge)"
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(m.title)
                        .setItems(arrayOf("▶ Play Next on Home Screen", pinLabel, "✕ Delete & Never Download Again")) { _, which ->
                            when (which) {
                                0 -> {
                                    vidMgr.requestPlayNext(m.id)
                                    Toast.makeText(this@MainActivity, "Queued next on Home Screen ▶", Toast.LENGTH_SHORT).show()
                                }
                                1 -> {
                                    val nowPinned = vidMgr.togglePin(m.id)
                                    Toast.makeText(this@MainActivity, if (nowPinned) "Pinned forever ★" else "Unpinned", Toast.LENGTH_SHORT).show()
                                }
                                else -> {
                                    vidMgr.banishVideo(m.id)
                                    Toast.makeText(this@MainActivity, "Removed & blocked", Toast.LENGTH_SHORT).show()
                                }
                            }
                            populateVaultList()
                            syncNasaStatus(forceLive = false)
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            vaultListContainer.addView(row)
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
