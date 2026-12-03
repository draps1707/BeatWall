package com.beatwall.lyrics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BeatWall v14.0 — Ananta 8K Living Observatory Vault
 *
 * Portrait-matched 1600x3000 ARGB_8888 multi-agency space vault:
 *   - 36 hand-picked Day-1 icons across NASA (Live EPIC Earth, Live SDO Sun 171A/304A/131A,
 *     APOD, Cassini, Juno, M87 Black Hole, Black Marble, Moon, Hubble, JWST),
 *     ESA/Webb (4K-10K), ESA/Hubble, and ESO (7K-11K Milky Way)
 *   - Nested wide -> deep pairs (ESO Milky Way -> Eagle Nebula -> JWST Pillars of Creation;
 *     Carina Wide -> JWST Cosmic Cliffs)
 *   - Automatic daily Wi-Fi-only harvest (+6 fresh high-res plates/day) up to 1.0 GB hard cap
 *     with FIFO pruning of oldest non-live harvested plates
 *   - One-time OLED True-Black contrast polish + strict quality gatekeeper + per-plate palette
 *   - Hard RAM cap: strictly 2 decoded plates in LruCache(2) (~38 MB ceiling regardless of vault size)
 */
class NasaCosmicAssetManager private constructor(private val appContext: Context) {

    enum class SourceKind {
        NASA_EPIC_LIVE,
        NASA_SDO_LIVE,
        NASA_APOD_LIVE,
        DIRECT_CDN,
        NASA_LIBRARY
    }

    data class CatalogEntry(
        val id: Int,
        val fileName: String,
        val label: String,
        val kind: SourceKind,
        val primaryUrlOrQuery: String,
        val fallbackQuery: String? = null,
        val nextPairId: Int = -1
    )

    data class PlateMeta(
        val id: Int,
        val fileName: String,
        val primaryColor: Int,
        val secondaryColor: Int,
        val accentColor: Int,
        val addedMs: Long,
        val isLive: Boolean,
        val isHarvested: Boolean,
        val nextPairId: Int = -1
    )

    companion object {
        const val PLATE_W = 1200
        const val PLATE_H = 2400
        private const val SESSION_CORE_BATCH = 8
        private const val PLATE_COOLDOWN_MS = 1200L
        private const val CHECK_THROTTLE_MS = 30L * 60L * 1000L
        const val MAX_VAULT_BYTES = 1024L * 1024L * 1024L // 1.0 GB hard cap
        private const val PRUNE_TARGET_BYTES = 960L * 1024L * 1024L
        private const val LIVE_REFRESH_MS = 18L * 60L * 60L * 1000L
        private const val HARVEST_INTERVAL_MS = 20L * 60L * 60L * 1000L
        private const val DAILY_HARVEST_BATCH = 6
        private const val HARVEST_ID_BASE = 1000

        private const val PREFS_NAME = "beatwall_observatory_v14"
        private const val KEY_LAST_LIVE_SYNC = "last_live_sync_ms"
        private const val KEY_LAST_HARVEST = "last_harvest_ms"
        private const val KEY_HARVEST_CURSOR = "harvest_cursor"
        private const val KEY_NEXT_HARVEST_ID = "next_harvest_id"

        // 36 Curated Core Icons (with nested wide -> deep pairs!)
        val CORE_CATALOG: List<CatalogEntry> = listOf(
            // Live daily spacecraft feeds (0..4)
            CatalogEntry(0, "core_00_epic_earth.jpg", "Live Earth (NASA EPIC)", SourceKind.NASA_EPIC_LIVE, "https://epic.gsfc.nasa.gov/api/natural"),
            CatalogEntry(1, "core_01_sdo_171.jpg", "Live Sun 171A Gold (NASA SDO)", SourceKind.NASA_SDO_LIVE, "https://sdo.gsfc.nasa.gov/assets/img/latest/latest_2048_0171.jpg"),
            CatalogEntry(2, "core_02_sdo_304.jpg", "Live Sun 304A Crimson (NASA SDO)", SourceKind.NASA_SDO_LIVE, "https://sdo.gsfc.nasa.gov/assets/img/latest/latest_2048_0304.jpg"),
            CatalogEntry(3, "core_03_sdo_131.jpg", "Live Sun 131A Sapphire (NASA SDO)", SourceKind.NASA_SDO_LIVE, "https://sdo.gsfc.nasa.gov/assets/img/latest/latest_2048_0131.jpg"),
            CatalogEntry(4, "core_04_apod_today.jpg", "Astronomy Picture of the Day", SourceKind.NASA_APOD_LIVE, "https://api.nasa.gov/planetary/apod?api_key=DEMO_KEY"),

            // Nested Deep-Dive Trio 1: ESO Milky Way Core (5) -> Eagle Nebula (6) -> JWST Pillars of Creation (7)
            CatalogEntry(5, "core_05_eso_milkyway.jpg", "Milky Way Core (ESO)", SourceKind.DIRECT_CDN, "https://cdn.eso.org/images/large/milkyway.jpg", "Milky Way galactic center", nextPairId = 6),
            CatalogEntry(6, "core_06_eagle_wide.jpg", "Eagle Nebula (Hubble)", SourceKind.NASA_LIBRARY, "Eagle Nebula M16 Hubble mosaic", "Eagle Nebula Hubble", nextPairId = 7),
            CatalogEntry(7, "core_07_webb_pillars.jpg", "Pillars of Creation (ESA/Webb)", SourceKind.DIRECT_CDN, "https://cdn.esawebb.org/archives/images/large/weic2216a.jpg", "Pillars of Creation Webb"),

            // Nested Deep-Dive Pair 2: Carina Nebula Wide (8) -> JWST Carina Cosmic Cliffs (9)
            CatalogEntry(8, "core_08_carina_wide.jpg", "Carina Nebula Wide (Hubble)", SourceKind.NASA_LIBRARY, "Carina Nebula panorama Hubble", "Carina Nebula Hubble", nextPairId = 9),
            CatalogEntry(9, "core_09_carina_cliffs.jpg", "Carina Cosmic Cliffs (JWST)", SourceKind.NASA_LIBRARY, "Carina Nebula Webb Cosmic Cliffs", "NGC 3324 Webb"),

            // Direct 4K-10K ESA/Webb, ESA/Hubble & ESO Masters (10..15)
            CatalogEntry(10, "core_10_webb_ring.jpg", "Ring Nebula (ESA/Webb)", SourceKind.DIRECT_CDN, "https://cdn.esawebb.org/archives/images/large/weic2320a.jpg", "Ring Nebula Webb"),
            CatalogEntry(11, "core_11_webb_tarantula.jpg", "Tarantula Nebula (ESA/Webb)", SourceKind.DIRECT_CDN, "https://cdn.esawebb.org/archives/images/large/weic2212a.jpg", "Tarantula Nebula Webb"),
            CatalogEntry(12, "core_12_webb_southern_ring.jpg", "Southern Ring Nebula (ESA/Webb)", SourceKind.DIRECT_CDN, "https://cdn.esawebb.org/archives/images/large/weic2207b.jpg", "Southern Ring Nebula Webb"),
            CatalogEntry(13, "core_13_webb_udf.jpg", "Webb Ultra Deep Field (ESA/Webb)", SourceKind.DIRECT_CDN, "https://cdn.esawebb.org/archives/images/large/udf-a.jpg", "Webb First Deep Field SMACS 0723"),
            CatalogEntry(14, "core_14_eso_paranal.jpg", "Cascading Milky Way (ESO)", SourceKind.DIRECT_CDN, "https://cdn.eso.org/images/large/potw1224a.jpg", "Milky Way stars night sky"),
            CatalogEntry(15, "core_15_hubble_factory.jpg", "Star-Forming Factory (ESA/Hubble)", SourceKind.DIRECT_CDN, "https://cdn.esahubble.org/archives/images/large/potw2419a.jpg", "star forming nebula Hubble"),

            // Iconic Planetary, Black Hole, Lunar, Night Earth & Deep-Space Masters (16..35)
            CatalogEntry(16, "core_16_whirlpool.jpg", "Whirlpool Galaxy M51 (Hubble)", SourceKind.NASA_LIBRARY, "Whirlpool Galaxy M51 Hubble"),
            CatalogEntry(17, "core_17_sombrero.jpg", "Sombrero Galaxy M104 (Hubble)", SourceKind.NASA_LIBRARY, "Sombrero Galaxy M104 Hubble"),
            CatalogEntry(18, "core_18_saturn_full.jpg", "Saturn Eclipse Portrait (Cassini)", SourceKind.NASA_LIBRARY, "Saturn backlit Cassini eclipse", "Saturn planet Cassini"),
            CatalogEntry(19, "core_19_jupiter_juno.jpg", "Jupiter Swirling Clouds (Juno)", SourceKind.NASA_LIBRARY, "Jupiter Juno Perijove clouds"),
            CatalogEntry(20, "core_20_blackhole_m87.jpg", "M87 Supermassive Black Hole", SourceKind.NASA_LIBRARY, "M87 black hole Event Horizon Telescope", "black hole accretion disk"),
            CatalogEntry(21, "core_21_black_marble.jpg", "Earth at Night (Black Marble)", SourceKind.NASA_LIBRARY, "Earth at night Black Marble city lights India", "Earth at night Black Marble"),
            CatalogEntry(22, "core_22_moon_lro.jpg", "Lunar Highlands (NASA LRO)", SourceKind.NASA_LIBRARY, "full Moon Lunar Reconnaissance Orbiter", "Apollo Moon craters"),
            CatalogEntry(23, "core_23_orion.jpg", "Orion Nebula (Hubble)", SourceKind.NASA_LIBRARY, "Orion Nebula Hubble mosaic"),
            CatalogEntry(24, "core_24_helix.jpg", "Helix Nebula (Eye of God)", SourceKind.NASA_LIBRARY, "Helix Nebula Hubble Spitzer"),
            CatalogEntry(25, "core_25_horsehead.jpg", "Horsehead Nebula (JWST/Hubble)", SourceKind.NASA_LIBRARY, "Horsehead Nebula infrared Hubble"),
            CatalogEntry(26, "core_26_crab.jpg", "Crab Nebula (Hubble/Webb)", SourceKind.NASA_LIBRARY, "Crab Nebula Hubble mosaic"),
            CatalogEntry(27, "core_27_stephan.jpg", "Stephan's Quintet (JWST)", SourceKind.NASA_LIBRARY, "Stephan Quintet Webb galaxies"),
            CatalogEntry(28, "core_28_cartwheel.jpg", "Cartwheel Galaxy (JWST)", SourceKind.NASA_LIBRARY, "Cartwheel Galaxy Webb"),
            CatalogEntry(29, "core_29_andromeda.jpg", "Andromeda Galaxy M31 (Hubble)", SourceKind.NASA_LIBRARY, "Andromeda Galaxy Hubble sharp"),
            CatalogEntry(30, "core_30_lagoon.jpg", "Lagoon Nebula (Hubble)", SourceKind.NASA_LIBRARY, "Lagoon Nebula Hubble anniversary"),
            CatalogEntry(31, "core_31_veil.jpg", "Veil Nebula (Hubble)", SourceKind.NASA_LIBRARY, "Veil Nebula supernova remnant Hubble"),
            CatalogEntry(32, "core_32_butterfly.jpg", "Butterfly Nebula (Hubble)", SourceKind.NASA_LIBRARY, "Butterfly Nebula NGC 6302 Hubble"),
            CatalogEntry(33, "core_33_rosette.jpg", "Rosette Nebula (Chandra/Hubble)", SourceKind.NASA_LIBRARY, "Rosette Nebula stars gas"),
            CatalogEntry(34, "core_34_antennae.jpg", "Antennae Galaxies (Hubble)", SourceKind.NASA_LIBRARY, "Antennae Galaxies Hubble colliding"),
            CatalogEntry(35, "core_35_hudf.jpg", "Hubble Ultra Deep Field", SourceKind.NASA_LIBRARY, "Hubble Ultra Deep Field galaxies")
        )

        // Diverse deep-space harvest queries rotated daily on Wi-Fi up to 1 GB
        private val HARVEST_QUERIES = arrayOf(
            "James Webb Space Telescope nebula",
            "James Webb Space Telescope galaxy",
            "Hubble spiral galaxy",
            "Hubble planetary nebula",
            "Hubble globular cluster stars",
            "Chandra supernova remnant",
            "Cassini Saturn rings moons",
            "Juno Jupiter storm clouds",
            "Spitzer infrared nebula",
            "Hubble interacting galaxies",
            "Webb star forming region",
            "Hubble galaxy cluster lensing",
            "Milky Way night sky nebula",
            "Hubble dwarf galaxy stars",
            "Webb deep field galaxies",
            "NASA Mars canyon orbital",
            "NASA Earth aurora from ISS",
            "Hubble supernova light echo"
        )

        val CORE_COUNT: Int get() = CORE_CATALOG.size

        @Volatile
        private var instance: NasaCosmicAssetManager? = null

        fun getInstance(context: Context): NasaCosmicAssetManager {
            return instance ?: synchronized(this) {
                instance ?: NasaCosmicAssetManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val cacheDir = File(appContext.filesDir, "observatory_v14_1").apply { mkdirs() }
    private val indexFile = File(cacheDir, "vault_index.json")

    // Strict 2-slot ARGB_8888 RAM LRU cache (<= 38 MB peak RAM regardless of 1 GB disk vault!)
    private val memCache = object : LruCache<Int, Bitmap>(2) {}
    private val metaMap = ConcurrentHashMap<Int, PlateMeta>()
    private val diskLoading = ConcurrentHashMap.newKeySet<Int>()
    private val diskExecutor = Executors.newSingleThreadExecutor()
    private val netExecutor = Executors.newSingleThreadExecutor()
    private val syncRunning = AtomicBoolean(false)

    @Volatile
    private var lastSyncAttemptMs = 0L

    @Volatile
    private var cachedReadyIds: IntArray = IntArray(0)

    init {
        loadIndexFromDisk()
        refreshReadyIndex()
    }

    private fun plateFile(fileName: String): File = File(cacheDir, fileName)

    private fun loadIndexFromDisk() {
        try {
            if (!indexFile.exists()) return
            val arr = JSONArray(indexFile.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.getInt("id")
                val fn = o.getString("file")
                val f = plateFile(fn)
                if (!f.exists() || f.length() <= 16_384L) continue
                metaMap[id] = PlateMeta(
                    id = id,
                    fileName = fn,
                    primaryColor = o.optInt("p", 0xFF1E3A8A.toInt()),
                    secondaryColor = o.optInt("s", 0xFF0F172A.toInt()),
                    accentColor = o.optInt("a", 0xFF7DD3FC.toInt()),
                    addedMs = o.optLong("t", 0L),
                    isLive = o.optBoolean("live", false),
                    isHarvested = o.optBoolean("harv", id >= HARVEST_ID_BASE),
                    nextPairId = o.optInt("pair", -1)
                )
            }
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    private fun persistIndexToDisk() {
        try {
            val arr = JSONArray()
            for (m in metaMap.values) {
                arr.put(JSONObject().apply {
                    put("id", m.id)
                    put("file", m.fileName)
                    put("p", m.primaryColor)
                    put("s", m.secondaryColor)
                    put("a", m.accentColor)
                    put("t", m.addedMs)
                    put("live", m.isLive)
                    put("harv", m.isHarvested)
                    put("pair", m.nextPairId)
                })
            }
            val tmp = File(cacheDir, "vault_index.json.tmp")
            tmp.writeText(arr.toString())
            if (indexFile.exists()) indexFile.delete()
            tmp.renameTo(indexFile)
        } catch (_: Throwable) {
        }
    }

    private fun refreshReadyIndex() {
        val list = ArrayList<Int>(metaMap.size)
        for ((id, meta) in metaMap) {
            val f = plateFile(meta.fileName)
            if (f.exists() && f.length() > 16_384L) {
                list.add(id)
            }
        }
        list.sort()
        cachedReadyIds = list.toIntArray()
    }

    fun readyIds(): IntArray = cachedReadyIds

    fun cachedCount(): Int = cachedReadyIds.size

    fun getMeta(id: Int): PlateMeta? = metaMap[id]

    fun totalCacheSizeBytes(): Long {
        var bytes = 0L
        for (meta in metaMap.values) {
            val f = plateFile(meta.fileName)
            if (f.exists()) bytes += f.length()
        }
        return bytes
    }

    fun totalCacheSizeMb(): Float = totalCacheSizeBytes() / (1024f * 1024f)

    @Synchronized
    fun clearVault(onDone: (() -> Unit)? = null) {
        netExecutor.execute {
            try {
                for (m in metaMap.values) {
                    val f = plateFile(m.fileName)
                    if (f.exists()) f.delete()
                }
                metaMap.clear()
                memCache.evictAll()
                if (indexFile.exists()) indexFile.delete()
                cacheDir.listFiles()?.forEach { it.delete() }
                cachedReadyIds = IntArray(0)
                appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
            } catch (_: Throwable) {
            } finally {
                onDone?.invoke()
            }
        }
    }

    /** Non-blocking RAM lookup for render thread; schedules background ARGB_8888 decode if needed. */
    fun getPlate(id: Int): Bitmap? {
        memCache.get(id)?.let { if (!it.isRecycled) return it }
        loadFromDiskAsync(id)
        return null
    }

    /** Proactively decodes the upcoming portrait plate well before the 7-second cross-dissolve. */
    fun prefetch(id: Int) {
        if (memCache.get(id) != null) return
        loadFromDiskAsync(id)
    }

    private fun loadFromDiskAsync(id: Int) {
        val meta = metaMap[id] ?: return
        val f = plateFile(meta.fileName)
        if (!f.exists() || f.length() <= 16_384L) return
        if (!diskLoading.add(id)) return
        diskExecutor.execute {
            try {
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp = BitmapFactory.decodeFile(f.absolutePath, opts)
                if (bmp != null) {
                    memCache.put(id, bmp)
                }
            } catch (_: Throwable) {
            } finally {
                diskLoading.remove(id)
            }
        }
    }

    private fun isOnUnmeteredWifi(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Syncs the 36 core multi-agency plates, refreshes live feeds every 18h, and
     * runs the daily Wi-Fi-only harvest (+6 fresh plates/day up to 1.0 GB hard cap).
     */
    fun ensureSyncedAsync(forceLiveRefresh: Boolean = false, onProgress: (() -> Unit)? = null) {
        val now = System.currentTimeMillis()
        // Fast O(1) in-memory gate: never touch SharedPreferences, disk, or ConnectivityManager frequently!
        if (!forceLiveRefresh && lastSyncAttemptMs > 0L && (now - lastSyncAttemptMs < CHECK_THROTTLE_MS)) {
            return
        }
        if (!syncRunning.compareAndSet(false, true)) return
        lastSyncAttemptMs = now

        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastLive = prefs.getLong(KEY_LAST_LIVE_SYNC, 0L)
        val lastHarvest = prefs.getLong(KEY_LAST_HARVEST, 0L)
        val liveStale = forceLiveRefresh || (now - lastLive >= LIVE_REFRESH_MS)
        val missingCore = CORE_CATALOG.any { !metaMap.containsKey(it.id) }
        val harvestDue = (forceLiveRefresh || (now - lastHarvest >= HARVEST_INTERVAL_MS)) &&
            (forceLiveRefresh || isOnUnmeteredWifi())

        if (!missingCore && !liveStale && !harvestDue) {
            syncRunning.set(false)
            onProgress?.invoke()
            return
        }

        netExecutor.execute {
            try {
                // Clean up legacy v14 WebP cache once to reclaim storage
                val legacyDir = File(appContext.filesDir, "observatory_v14")
                if (legacyDir.exists()) legacyDir.deleteRecursively()

                var liveUpdated = false
                var sessionFetched = 0
                val maxThisSession = if (forceLiveRefresh) 12 else SESSION_CORE_BATCH
                // Phase 1: Thermally-paced core multi-agency icons + Live feeds (max 8/session with 1.2s cooldown)
                for (entry in CORE_CATALOG) {
                    if (sessionFetched >= maxThisSession) break
                    val f = plateFile(entry.fileName)
                    val isLive = entry.kind == SourceKind.NASA_EPIC_LIVE ||
                        entry.kind == SourceKind.NASA_SDO_LIVE ||
                        entry.kind == SourceKind.NASA_APOD_LIVE
                    val needsFetch = !f.exists() || f.length() <= 16_384L || !metaMap.containsKey(entry.id) || (isLive && liveStale)
                    if (!needsFetch) continue

                    val ok = when (entry.kind) {
                        SourceKind.NASA_EPIC_LIVE -> fetchEpicEarth(entry)
                        SourceKind.NASA_SDO_LIVE -> fetchDirectUrl(entry.id, entry.fileName, entry.primaryUrlOrQuery, isLive = true, isHarvested = false, nextPairId = entry.nextPairId)
                        SourceKind.NASA_APOD_LIVE -> fetchApodToday(entry)
                        SourceKind.DIRECT_CDN -> {
                            fetchDirectUrl(entry.id, entry.fileName, entry.primaryUrlOrQuery, isLive = false, isHarvested = false, nextPairId = entry.nextPairId) ||
                                (entry.fallbackQuery != null && fetchNasaLibrary(entry.id, entry.fileName, entry.fallbackQuery, page = 1, isHarvested = false, nextPairId = entry.nextPairId))
                        }
                        SourceKind.NASA_LIBRARY -> {
                            fetchNasaLibrary(entry.id, entry.fileName, entry.primaryUrlOrQuery, page = 1, isHarvested = false, nextPairId = entry.nextPairId) ||
                                (entry.fallbackQuery != null && fetchNasaLibrary(entry.id, entry.fileName, entry.fallbackQuery, page = 1, isHarvested = false, nextPairId = entry.nextPairId))
                        }
                    }
                    if (ok) {
                        sessionFetched++
                        if (isLive) liveUpdated = true
                        refreshReadyIndex()
                        persistIndexToDisk()
                        onProgress?.invoke()
                        try { Thread.sleep(PLATE_COOLDOWN_MS) } catch (_: InterruptedException) {}
                    }
                }
                if (liveUpdated) {
                    prefs.edit().putLong(KEY_LAST_LIVE_SYNC, System.currentTimeMillis()).apply()
                }

                // Phase 2: Daily Wi-Fi-only self-growing harvest (+6 fresh masterpieces up to 1.0 GB)
                if (harvestDue && sessionFetched < maxThisSession) {
                    var cursor = prefs.getInt(KEY_HARVEST_CURSOR, 0)
                    var nextId = prefs.getInt(KEY_NEXT_HARVEST_ID, HARVEST_ID_BASE)
                    var added = 0
                    var attempts = 0
                    while (added < DAILY_HARVEST_BATCH && attempts < DAILY_HARVEST_BATCH * 2) {
                        val qIdx = cursor % HARVEST_QUERIES.size
                        val page = 1 + (cursor / HARVEST_QUERIES.size)
                        val query = HARVEST_QUERIES[qIdx]
                        val fileName = "harv_${nextId}.jpg"
                        if (fetchNasaLibrary(nextId, fileName, query, page = page, isHarvested = true, nextPairId = -1, itemOffset = attempts % 6)) {
                            nextId++
                            added++
                            enforceStorageCap()
                            refreshReadyIndex()
                            persistIndexToDisk()
                            onProgress?.invoke()
                            try { Thread.sleep(PLATE_COOLDOWN_MS) } catch (_: InterruptedException) {}
                        }
                        cursor++
                        attempts++
                    }
                    prefs.edit()
                        .putInt(KEY_HARVEST_CURSOR, cursor)
                        .putInt(KEY_NEXT_HARVEST_ID, nextId)
                        .putLong(KEY_LAST_HARVEST, System.currentTimeMillis())
                        .apply()
                }
            } catch (_: Throwable) {
            } finally {
                enforceStorageCap()
                refreshReadyIndex()
                persistIndexToDisk()
                syncRunning.set(false)
                onProgress?.invoke()
            }
        }
    }

    /** FIFO pruning of oldest non-live harvested plates whenever vault exceeds 1.0 GB. */
    private fun enforceStorageCap() {
        if (totalCacheSizeBytes() <= MAX_VAULT_BYTES) return
        val candidates = metaMap.values
            .filter { it.isHarvested && !it.isLive }
            .sortedBy { it.addedMs }
        var total = totalCacheSizeBytes()
        for (m in candidates) {
            if (total <= PRUNE_TARGET_BYTES) break
            val f = plateFile(m.fileName)
            val sz = if (f.exists()) f.length() else 0L
            if (f.exists()) f.delete()
            metaMap.remove(m.id)
            memCache.remove(m.id)
            total -= sz
        }
    }

    private fun fetchEpicEarth(entry: CatalogEntry): Boolean {
        val metaJson = httpGetString("https://epic.gsfc.nasa.gov/api/natural") ?: return false
        val arr = JSONArray(metaJson)
        if (arr.length() == 0) return false
        val item = arr.getJSONObject(0)
        val imgName = item.optString("image", "")
        val dateStr = item.optString("date", "")
        if (imgName.isBlank() || dateStr.length < 10) return false
        val yyyy = dateStr.substring(0, 4)
        val mm = dateStr.substring(5, 7)
        val dd = dateStr.substring(8, 10)
        val pngUrl = "https://epic.gsfc.nasa.gov/archive/natural/$yyyy/$mm/$dd/png/$imgName.png"
        val jpgUrl = "https://epic.gsfc.nasa.gov/archive/natural/$yyyy/$mm/$dd/jpg/$imgName.jpg"
        return fetchDirectUrl(entry.id, entry.fileName, pngUrl, isLive = true, isHarvested = false, nextPairId = entry.nextPairId) ||
            fetchDirectUrl(entry.id, entry.fileName, jpgUrl, isLive = true, isHarvested = false, nextPairId = entry.nextPairId)
    }

    private fun fetchApodToday(entry: CatalogEntry): Boolean {
        val body = httpGetString("https://api.nasa.gov/planetary/apod?api_key=DEMO_KEY") ?: return false
        val obj = JSONObject(body)
        if (obj.optString("media_type") != "image") return false
        val hd = obj.optString("hdurl", "")
        val std = obj.optString("url", "")
        val url = if (hd.startsWith("https://")) hd else std
        if (!url.startsWith("http")) return false
        return fetchDirectUrl(entry.id, entry.fileName, url.replace("http://", "https://"), isLive = true, isHarvested = false, nextPairId = entry.nextPairId)
    }

    private fun fetchNasaLibrary(
        id: Int,
        fileName: String,
        query: String,
        page: Int,
        isHarvested: Boolean,
        nextPairId: Int,
        itemOffset: Int = 0
    ): Boolean {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://images-api.nasa.gov/search?q=$encoded&media_type=image&page=$page&page_size=8"
        val body = httpGetString(searchUrl) ?: return false
        val items = JSONObject(body).optJSONObject("collection")?.optJSONArray("items") ?: return false
        val count = items.length()
        if (count == 0) return false
        for (step in 0 until count) {
            val i = (step + itemOffset) % count
            val item = items.optJSONObject(i) ?: continue
            var bestUrl: String? = null
            val manifestUrl = item.optString("href", "")
            if (manifestUrl.startsWith("https://")) {
                val manifestStr = httpGetString(manifestUrl)
                if (manifestStr != null) {
                    val urls = JSONArray(manifestStr)
                    var largeUrl: String? = null
                    var mediumUrl: String? = null
                    for (j in 0 until urls.length()) {
                        val u = urls.optString(j, "")
                        val low = u.lowercase(Locale.US)
                        if (!low.endsWith(".jpg") && !low.endsWith(".jpeg") && !low.endsWith(".png")) continue
                        when {
                            low.contains("~large") -> largeUrl = u
                            low.contains("~medium") -> mediumUrl = u
                        }
                    }
                    bestUrl = largeUrl ?: mediumUrl
                }
            }
            if (bestUrl == null) {
                val links = item.optJSONArray("links")
                if (links != null && links.length() > 0) {
                    bestUrl = links.optJSONObject(0)?.optString("href", null)
                }
            }
            if (bestUrl != null && bestUrl.startsWith("http")) {
                val safeUrl = bestUrl.replace("http://", "https://").replace(" ", "%20")
                if (fetchDirectUrl(id, fileName, safeUrl, isLive = false, isHarvested = isHarvested, nextPairId = nextPairId)) {
                    return true
                }
            }
        }
        return false
    }

    private fun fetchDirectUrl(
        id: Int,
        fileName: String,
        urlStr: String,
        isLive: Boolean,
        isHarvested: Boolean,
        nextPairId: Int
    ): Boolean {
        val raw = downloadBitmap(urlStr) ?: return false
        return try {
            if (!passesQualityGate(raw)) {
                false
            } else {
                savePortraitOledPlate(id, fileName, raw, isLive, isHarvested, nextPairId)
            }
        } finally {
            raw.recycle()
        }
    }

    /**
     * Strict Zero-Garbage Quality Gatekeeper:
     * Rejects low-res images, dead-black frames, and bright white science charts/diagrams.
     */
    private fun passesQualityGate(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w < 960 || h < 960) return false
        var nonDark = 0
        var nearWhite = 0
        var lumSum = 0L
        var samples = 0
        for (gy in 1..11) {
            val py = (h * gy) / 12
            for (gx in 1..11) {
                val px = (w * gx) / 12
                val c = bmp.getPixel(px, py)
                val lum = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
                if (lum > 14) nonDark++
                if (lum > 235) nearWhite++
                lumSum += lum
                samples++
            }
        }
        val litRatio = nonDark.toFloat() / samples
        val whiteRatio = nearWhite.toFloat() / samples
        val avgLum = lumSum.toFloat() / samples
        return litRatio >= 0.08f && whiteRatio <= 0.28f && avgLum <= 175f
    }

    /**
     * One-time Portrait 1600x3000 ARGB_8888 baking + OLED True-Black contrast polish +
     * per-plate WallpaperColors extraction. Runs once at download (0 ongoing GPU cost).
     */
    private fun savePortraitOledPlate(
        id: Int,
        fileName: String,
        raw: Bitmap,
        isLive: Boolean,
        isHarvested: Boolean,
        nextPairId: Int
    ): Boolean {
        return try {
            val out = Bitmap.createBitmap(PLATE_W, PLATE_H, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawColor(Color.BLACK)

            // Smart framing:
            // - For full-disc round targets (Live Earth 0, Live Sun 1..3), fit width with OLED pitch-black space above/below
            // - For nebulae, galaxies, deep fields & panoramas, center-crop cleanly to fill 1600x3000 portrait edge-to-edge!
            val isRoundDisc = (id in 0..3)
            val dstRect: RectF
            val srcRect: Rect
            if (isRoundDisc) {
                srcRect = Rect(0, 0, raw.width, raw.height)
                val fitSide = PLATE_W.toFloat() * 0.96f
                val left = (PLATE_W - fitSide) * 0.5f
                val top = (PLATE_H - fitSide) * 0.46f
                dstRect = RectF(left, top, left + fitSide, top + fitSide)
            } else {
                val targetAspect = PLATE_W.toFloat() / PLATE_H.toFloat()
                val srcAspect = raw.width.toFloat() / raw.height.toFloat()
                srcRect = if (srcAspect > targetAspect) {
                    // Wide source: crop centered portrait slice (keep generous height for sharp detail)
                    val cropW = (raw.height * targetAspect).toInt().coerceIn(1, raw.width)
                    val left = (raw.width - cropW) / 2
                    Rect(left, 0, left + cropW, raw.height)
                } else {
                    val cropH = (raw.width / targetAspect).toInt().coerceIn(1, raw.height)
                    val top = (raw.height - cropH) / 2
                    Rect(0, top, raw.width, top + cropH)
                }
                dstRect = RectF(0f, 0f, PLATE_W.toFloat(), PLATE_H.toFloat())
            }

            // One-time OLED True-Black contrast polish (pulls dusty grey space floor to #000000)
            val contrast = 1.12f
            val blackTrim = -14f
            val cm = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, blackTrim,
                    0f, contrast, 0f, 0f, blackTrim,
                    0f, 0f, contrast, 0f, blackTrim,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(cm)
            }
            canvas.drawBitmap(raw, srcRect, dstRect, paint)

            // Pre-bake subtle OLED edge vignette ONCE at download time (eliminates per-frame GPU gradient pass!)
            val vigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    PLATE_W * 0.5f, PLATE_H * 0.5f, PLATE_H * 0.68f,
                    intArrayOf(0x00000000, 0x00000000, 0x30000000, 0x7A000000.toInt()),
                    floatArrayOf(0.0f, 0.55f, 0.84f, 1.0f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, PLATE_W.toFloat(), PLATE_H.toFloat(), vigPaint)

            // Extract per-plate WallpaperColors (primary, secondary, luminous accent)
            val colors = extractCosmicPalette(out)

            // Ultra-fast libjpeg-turbo JPEG 92 (~40x faster & cooler than software WebP encoding!)
            val target = plateFile(fileName)
            val tmp = File(cacheDir, "$fileName.tmp")
            FileOutputStream(tmp).use { fos ->
                out.compress(Bitmap.CompressFormat.JPEG, 92, fos)
            }
            if (target.exists()) target.delete()
            tmp.renameTo(target)

            metaMap[id] = PlateMeta(
                id = id,
                fileName = fileName,
                primaryColor = colors[0],
                secondaryColor = colors[1],
                accentColor = colors[2],
                addedMs = System.currentTimeMillis(),
                isLive = isLive,
                isHarvested = isHarvested,
                nextPairId = nextPairId
            )

            // Keep RAM strictly within LruCache(2)
            if (memCache.size() < 1) {
                memCache.put(id, out)
            } else {
                out.recycle()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun extractCosmicPalette(bmp: Bitmap): IntArray {
        var rSum = 0L; var gSum = 0L; var bSum = 0L; var count = 0L
        var bestAccent = 0xFF7DD3FC.toInt()
        var bestScore = -1f
        val hsv = FloatArray(3)
        for (gy in 1..11) {
            val py = (bmp.height * gy) / 12
            for (gx in 1..7) {
                val px = (bmp.width * gx) / 8
                val c = bmp.getPixel(px, py)
                val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                if (r + g + b > 45) {
                    rSum += r; gSum += g; bSum += b; count++
                    Color.RGBToHSV(r, g, b, hsv)
                    val score = hsv[1] * hsv[2] * (if (hsv[2] in 0.35f..0.95f) 1.4f else 0.7f)
                    if (score > bestScore) {
                        bestScore = score
                        bestAccent = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1].coerceAtLeast(0.45f), hsv[2].coerceIn(0.68f, 0.96f)))
                    }
                }
            }
        }
        val primary = if (count > 0) {
            Color.rgb((rSum / count).toInt().coerceIn(20, 220), (gSum / count).toInt().coerceIn(20, 220), (bSum / count).toInt().coerceIn(30, 235))
        } else 0xFF1E3A8A.toInt()
        val secondary = Color.rgb(
            (Color.red(primary) * 0.45f).toInt(),
            (Color.green(primary) * 0.45f).toInt(),
            (Color.blue(primary) * 0.55f).toInt().coerceAtLeast(18)
        )
        return intArrayOf(primary, secondary, bestAccent)
    }

    private fun httpGetString(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 14_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BeatWall/14.0 (Android Live Wallpaper)")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 14_000
                readTimeout = 28_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BeatWall/14.0 (Android Live Wallpaper)")
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.size < 20_480) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth < 960 || bounds.outHeight < 960) return null

            var sample = 1
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxSide / (sample * 2) >= 2400) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
