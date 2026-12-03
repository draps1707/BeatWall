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
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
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
    private lateinit var btnModeBiomes: Button
    private lateinit var sectionAura: View
    private lateinit var sectionBiomes: View

    // Luminous Aura controls
    private lateinit var btnAuraShuffle: Button
    private lateinit var btnAuraStyle: Button
    private lateinit var btnAuraColorMode: Button
    private lateinit var btnAuraPalettePicker: Button
    private lateinit var btnAuraSpeed: Button
    private lateinit var swInheritSong: MaterialSwitch
    private lateinit var swFreshUnlock: MaterialSwitch
    private lateinit var swTiltShimmer: MaterialSwitch
    private lateinit var swCircadianComfort: MaterialSwitch
    private lateinit var swChargingRipple: MaterialSwitch

    // Living Biomes & Sky controls
    private lateinit var txtLocationCity: TextView
    private lateinit var txtSkyMetrics: TextView
    private lateinit var edtCityInput: EditText
    private lateinit var btnPickTime: Button
    private lateinit var btnWorldDropdown: Button
    private lateinit var txtAlmanacHeader: TextView
    private lateinit var txtAlmanacBody: TextView
    private lateinit var btnSetWallpaper: Button

    private var bindingAuraSwitches = false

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

        btnAuraShuffle = findViewById(R.id.btnAuraShuffle)
        btnAuraStyle = findViewById(R.id.btnAuraStyle)
        btnAuraColorMode = findViewById(R.id.btnAuraColorMode)
        btnAuraPalettePicker = findViewById(R.id.btnAuraPalettePicker)
        btnAuraSpeed = findViewById(R.id.btnAuraSpeed)
        swInheritSong = findViewById(R.id.swInheritSong)
        swFreshUnlock = findViewById(R.id.swFreshUnlock)
        swTiltShimmer = findViewById(R.id.swTiltShimmer)
        swCircadianComfort = findViewById(R.id.swCircadianComfort)
        swChargingRipple = findViewById(R.id.swChargingRipple)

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

        // Mode switcher: Luminous Aura vs Living Biomes
        btnModeAura.setOnClickListener {
            AuraPreferences.setWallpaperMode(this, WallpaperMode.AURA)
            updateAuraUi()
        }
        btnModeBiomes.setOnClickListener {
            AuraPreferences.setWallpaperMode(this, WallpaperMode.BIOMES)
            updateAuraUi()
        }

        // Luminous Aura Studio controls
        btnAuraShuffle.setOnClickListener {
            val cfg = AuraPreferences.load(this)
            if (cfg.colorMode == AuraColorMode.FIXED_PALETTE) {
                val next = (cfg.pinnedPaletteIndex + 1) % AuraPaletteEngine.curatedPalettes.size
                AuraPreferences.setPinnedPaletteIndex(this, next)
                Toast.makeText(this, "Palette: ${AuraPaletteEngine.curatedAt(next).name}", Toast.LENGTH_SHORT).show()
            } else {
                AuraPreferences.bumpShuffleSeed(this)
                Toast.makeText(this, "Shuffled to a fresh Aura mood", Toast.LENGTH_SHORT).show()
            }
            updateAuraUi()
        }

        btnAuraStyle.setOnClickListener {
            val styles = AuraStyle.values()
            val labels = Array(styles.size) { i -> "${styles[i].title}\n${styles[i].subtitle}" }
            val current = AuraPreferences.load(this).style.id
            AlertDialog.Builder(this)
                .setTitle("Select Fluid Texture")
                .setSingleChoiceItems(labels, current) { dialog, which ->
                    AuraPreferences.setStyle(this, styles[which])
                    updateAuraUi()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        btnAuraColorMode.setOnClickListener {
            val modes = AuraColorMode.values()
            val labels = Array(modes.size) { i -> modes[i].title }
            val current = AuraPreferences.load(this).colorMode.id
            AlertDialog.Builder(this)
                .setTitle("Select Color Engine")
                .setSingleChoiceItems(labels, current) { dialog, which ->
                    AuraPreferences.setColorMode(this, modes[which])
                    updateAuraUi()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        btnAuraPalettePicker.setOnClickListener {
            val palettes = AuraPaletteEngine.curatedPalettes
            val labels = Array(palettes.size) { i -> "${i + 1}. ${palettes[i].name}" }
            val current = AuraPreferences.load(this).pinnedPaletteIndex.coerceIn(0, palettes.lastIndex)
            AlertDialog.Builder(this)
                .setTitle("Pin Masterpiece Palette")
                .setSingleChoiceItems(labels, current) { dialog, which ->
                    AuraPreferences.setPinnedPaletteIndex(this, which)
                    updateAuraUi()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        btnAuraSpeed.setOnClickListener {
            val speeds = AuraMotionSpeed.values()
            val labels = Array(speeds.size) { i -> speeds[i].title }
            val current = AuraPreferences.load(this).speed.id
            AlertDialog.Builder(this)
                .setTitle("Select Motion Tempo")
                .setSingleChoiceItems(labels, current) { dialog, which ->
                    AuraPreferences.setSpeed(this, speeds[which])
                    updateAuraUi()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        swInheritSong.setOnCheckedChangeListener { _, checked ->
            if (!bindingAuraSwitches) AuraPreferences.setBool(this, AuraPreferences.KEY_AURA_INHERIT_SONG, checked)
        }
        swFreshUnlock.setOnCheckedChangeListener { _, checked ->
            if (!bindingAuraSwitches) AuraPreferences.setBool(this, AuraPreferences.KEY_AURA_FRESH_UNLOCK, checked)
        }
        swTiltShimmer.setOnCheckedChangeListener { _, checked ->
            if (!bindingAuraSwitches) AuraPreferences.setBool(this, AuraPreferences.KEY_AURA_TILT, checked)
        }
        swCircadianComfort.setOnCheckedChangeListener { _, checked ->
            if (!bindingAuraSwitches) AuraPreferences.setBool(this, AuraPreferences.KEY_AURA_CIRCADIAN, checked)
        }
        swChargingRipple.setOnCheckedChangeListener { _, checked ->
            if (!bindingAuraSwitches) AuraPreferences.setBool(this, AuraPreferences.KEY_AURA_CHARGING, checked)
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
        updateAuraUi()
        updatePreviewButtons()
        refreshUi()
        refreshSkyCard()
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

    private fun updateAuraUi() {
        val cfg = AuraPreferences.load(this)
        val isAura = cfg.mode == WallpaperMode.AURA

        sectionAura.visibility = if (isAura) View.VISIBLE else View.GONE
        sectionBiomes.visibility = if (isAura) View.GONE else View.VISIBLE

        btnModeAura.setBackgroundColor(if (isAura) 0xFF38BDF8.toInt() else Color.TRANSPARENT)
        btnModeAura.setTextColor(if (isAura) 0xFF04060A.toInt() else 0xFFCBD5E1.toInt())
        btnModeBiomes.setBackgroundColor(if (!isAura) 0xFF38BDF8.toInt() else Color.TRANSPARENT)
        btnModeBiomes.setTextColor(if (!isAura) 0xFF04060A.toInt() else 0xFFCBD5E1.toInt())

        btnAuraStyle.text = "Texture: ${cfg.style.title} ▾"
        btnAuraColorMode.text = "Colors: ${cfg.colorMode.title} ▾"
        btnAuraSpeed.text = "Motion: ${cfg.speed.title} ▾"

        if (cfg.colorMode == AuraColorMode.FIXED_PALETTE) {
            val pal = AuraPaletteEngine.curatedAt(cfg.pinnedPaletteIndex)
            val displayIdx = ((cfg.pinnedPaletteIndex % AuraPaletteEngine.curatedPalettes.size) + AuraPaletteEngine.curatedPalettes.size) % AuraPaletteEngine.curatedPalettes.size + 1
            btnAuraPalettePicker.text = "Palette: $displayIdx. ${pal.name} ▾"
            btnAuraPalettePicker.visibility = View.VISIBLE
            btnAuraShuffle.text = "Next"
        } else {
            btnAuraPalettePicker.visibility = View.GONE
            btnAuraShuffle.text = "Shuffle"
        }

        bindingAuraSwitches = true
        swInheritSong.isChecked = cfg.inheritSongPalette
        swFreshUnlock.isChecked = cfg.freshOnUnlock
        swTiltShimmer.isChecked = cfg.tiltShimmer
        swCircadianComfort.isChecked = cfg.circadianComfort
        swChargingRipple.isChecked = cfg.chargingRipple
        bindingAuraSwitches = false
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
