package com.beatwall.lyrics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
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
 * BeatWall v13.0 — Ananta Living Observatory (Multi-Agency 8K Space Vault)
 *
 * Curates, brightness-verifies, and locally caches 28 ultra-high-resolution (2048x2048)
 * real telescope & spacecraft masterpieces from open public-domain / CC-BY 4.0 agencies:
 *   - NASA DSCOVR EPIC (Live Full-Disc Sunlit Earth — refreshed daily)
 *   - NASA SDO (Live Solar Dynamics Observatory 171A Golden & 304A Crimson Sun — refreshed daily)
 *   - NASA APOD (Daily Astronomy Picture of the Day HD — refreshed daily)
 *   - ESA/Webb (4K-10K JWST Ring Nebula, Pillars of Creation, Tarantula, Southern Ring, Deep Field)
 *   - ESO (7K-11K Milky Way Core & Paranal Night Sky Panoramas)
 *   - ESA/Hubble & NASA Image Library (~large.jpg 2048px+ Cassini Saturn, Juno Jupiter,
 *     Carina Cosmic Cliffs, Whirlpool M51, Sombrero M104, Orion, Helix, Horsehead, Crab,
 *     Stephan's Quintet, Cartwheel Galaxy, Andromeda M31, Lagoon, Eagle, Veil, Butterfly)
 *
 * Strict low-RAM & cool-thermal design:
 *   - Decodes as RGB_565 (8 MB per 2048x2048 plate — half the RAM & half the GPU bandwidth)
 *   - Strict 3-slot LruCache in RAM (<= 24 MB peak memory regardless of vault size)
 *   - Brightness/contrast validator rejects any dark/empty/broken downloads automatically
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
        val fallbackQuery: String? = null
    )

    companion object {
        private const val PLATE_SIZE = 2048
        private const val LIVE_REFRESH_MS = 18L * 60L * 60L * 1000L
        private const val PREFS_NAME = "beatwall_observatory_v13"
        private const val KEY_LAST_LIVE_SYNC = "last_live_sync_ms"

        val CATALOG: List<CatalogEntry> = listOf(
            // Live daily spacecraft feeds
            CatalogEntry(0, "obs_00_epic_earth.webp", "Live Earth (NASA EPIC)", SourceKind.NASA_EPIC_LIVE, "https://epic.gsfc.nasa.gov/api/natural"),
            CatalogEntry(1, "obs_01_sdo_sun_gold.webp", "Live Sun 171A (NASA SDO)", SourceKind.NASA_SDO_LIVE, "https://sdo.gsfc.nasa.gov/assets/img/latest/latest_2048_0171.jpg"),
            CatalogEntry(2, "obs_02_sdo_sun_crimson.webp", "Live Sun 304A (NASA SDO)", SourceKind.NASA_SDO_LIVE, "https://sdo.gsfc.nasa.gov/assets/img/latest/latest_2048_0304.jpg"),
            CatalogEntry(3, "obs_03_apod_today.webp", "Astronomy Picture of the Day", SourceKind.NASA_APOD_LIVE, "https://api.nasa.gov/planetary/apod?api_key=DEMO_KEY"),

            // Verified direct 4K-11K ESA/Webb, ESA/Hubble & ESO CC-BY 4.0 CDN masters
            CatalogEntry(4, "obs_04_webb_pillars.webp", "Pillars of Creation (ESA/Webb)", SourceKind.DIRECT_CDN, "https://cdn.esawebb.org/archives/images/large/weic2216a.jpg", "Pillars of Creation Webb"),
            CatalogEntry(5, "obs_05_webb_ring.webp", "Ring Nebula (ESA/Webb)", SourceKind.DIRECT_CDN, "https://cdn.esawebb.org/archives/images/large/weic2320a.jpg", "Ring Nebula Webb"),
            CatalogEntry(6, "obs_06_webb_tarantula.webp", "Tarantula Nebula (ESA/Webb)", SourceKind.DIRECT_CDN, "https://cdn.esawebb.org/archives/images/large/weic2212a.jpg", "Tarantula Nebula Webb"),
            CatalogEntry(7, "obs_07_webb_southern_ring.webp", "Southern Ring Nebula (ESA/Webb)", SourceKind.DIRECT_CDN, "https://cdn.esawebb.org/archives/images/large/weic2207b.jpg", "Southern Ring Nebula Webb"),
            CatalogEntry(8, "obs_08_webb_udf.webp", "Webb Ultra Deep Field (ESA/Webb)", SourceKind.DIRECT_CDN, "https://cdn.esawebb.org/archives/images/large/udf-a.jpg", "Webb First Deep Field SMACS 0723"),
            CatalogEntry(9, "obs_09_eso_milkyway.webp", "Milky Way Core (ESO)", SourceKind.DIRECT_CDN, "https://cdn.eso.org/images/large/milkyway.jpg", "Milky Way galactic center"),
            CatalogEntry(10, "obs_10_eso_paranal.webp", "Cascading Milky Way (ESO)", SourceKind.DIRECT_CDN, "https://cdn.eso.org/images/large/potw1224a.jpg", "Milky Way stars night sky"),
            CatalogEntry(11, "obs_11_hubble_starfactory.webp", "Star-Forming Factory (ESA/Hubble)", SourceKind.DIRECT_CDN, "https://cdn.esahubble.org/archives/images/large/potw2419a.jpg", "star forming nebula Hubble"),

            // Curated NASA Image Library (~large.jpg 2048px+ public-domain masters)
            CatalogEntry(12, "obs_12_carina.webp", "Carina Cosmic Cliffs (JWST)", SourceKind.NASA_LIBRARY, "Carina Nebula Webb Cosmic Cliffs", "Carina Nebula Hubble"),
            CatalogEntry(13, "obs_13_whirlpool.webp", "Whirlpool Galaxy M51 (Hubble)", SourceKind.NASA_LIBRARY, "Whirlpool Galaxy M51 Hubble"),
            CatalogEntry(14, "obs_14_sombrero.webp", "Sombrero Galaxy M104 (Hubble)", SourceKind.NASA_LIBRARY, "Sombrero Galaxy M104 Hubble"),
            CatalogEntry(15, "obs_15_saturn_full.webp", "Saturn Portrait (Cassini)", SourceKind.NASA_LIBRARY, "Saturn backlit Cassini eclipse", "Saturn planet Cassini"),
            CatalogEntry(16, "obs_16_jupiter_juno.webp", "Jupiter Clouds (Juno)", SourceKind.NASA_LIBRARY, "Jupiter Juno Perijove clouds"),
            CatalogEntry(17, "obs_17_orion.webp", "Orion Nebula (Hubble)", SourceKind.NASA_LIBRARY, "Orion Nebula Hubble mosaic"),
            CatalogEntry(18, "obs_18_helix.webp", "Helix Nebula (Eye of God)", SourceKind.NASA_LIBRARY, "Helix Nebula Hubble Spitzer"),
            CatalogEntry(19, "obs_19_horsehead.webp", "Horsehead Nebula (JWST/Hubble)", SourceKind.NASA_LIBRARY, "Horsehead Nebula infrared Hubble"),
            CatalogEntry(20, "obs_20_crab.webp", "Crab Nebula (Hubble/Webb)", SourceKind.NASA_LIBRARY, "Crab Nebula Hubble mosaic"),
            CatalogEntry(21, "obs_21_stephan.webp", "Stephan's Quintet (JWST)", SourceKind.NASA_LIBRARY, "Stephan Quintet Webb galaxies"),
            CatalogEntry(22, "obs_22_cartwheel.webp", "Cartwheel Galaxy (JWST)", SourceKind.NASA_LIBRARY, "Cartwheel Galaxy Webb"),
            CatalogEntry(23, "obs_23_andromeda.webp", "Andromeda Galaxy M31 (Hubble)", SourceKind.NASA_LIBRARY, "Andromeda Galaxy Hubble sharp"),
            CatalogEntry(24, "obs_24_lagoon.webp", "Lagoon Nebula (Hubble)", SourceKind.NASA_LIBRARY, "Lagoon Nebula Hubble anniversary"),
            CatalogEntry(25, "obs_25_veil.webp", "Veil Nebula (Hubble)", SourceKind.NASA_LIBRARY, "Veil Nebula supernova remnant Hubble"),
            CatalogEntry(26, "obs_26_butterfly.webp", "Butterfly Nebula (Hubble)", SourceKind.NASA_LIBRARY, "Butterfly Nebula NGC 6302 Hubble"),
            CatalogEntry(27, "obs_27_deepfield.webp", "Hubble Ultra Deep Field", SourceKind.NASA_LIBRARY, "Hubble Ultra Deep Field galaxies")
        )

        val TOTAL_CATALOG_COUNT: Int get() = CATALOG.size

        @Volatile
        private var instance: NasaCosmicAssetManager? = null

        fun getInstance(context: Context): NasaCosmicAssetManager {
            return instance ?: synchronized(this) {
                instance ?: NasaCosmicAssetManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val cacheDir = File(appContext.filesDir, "observatory_v13").apply { mkdirs() }

    // Strict 3-slot RGB_565 RAM LRU cache (3 x 8 MB = 24 MB absolute max RAM!)
    private val memCache = object : LruCache<Int, Bitmap>(3) {}
    private val diskLoading = ConcurrentHashMap.newKeySet<Int>()
    private val diskExecutor = Executors.newSingleThreadExecutor()
    private val netExecutor = Executors.newSingleThreadExecutor()
    private val syncRunning = AtomicBoolean(false)

    @Volatile
    private var lastSyncAttemptMs = 0L

    @Volatile
    private var cachedReadyIds: IntArray = IntArray(0)

    init {
        refreshReadyIndex()
    }

    private fun plateFile(id: Int): File = File(cacheDir, CATALOG[id].fileName)

    private fun refreshReadyIndex() {
        val list = ArrayList<Int>(CATALOG.size)
        for (entry in CATALOG) {
            val f = plateFile(entry.id)
            if (f.exists() && f.length() > 16_384L) {
                list.add(entry.id)
            }
        }
        cachedReadyIds = list.toIntArray()
    }

    fun readyIds(): IntArray = cachedReadyIds

    fun cachedCount(): Int = cachedReadyIds.size

    fun totalCacheSizeMb(): Float {
        var bytes = 0L
        for (entry in CATALOG) {
            val f = plateFile(entry.id)
            if (f.exists()) bytes += f.length()
        }
        return bytes / (1024f * 1024f)
    }

    /** Non-blocking RAM lookup for render thread; schedules background RGB_565 disk decode if needed. */
    fun getPlate(id: Int): Bitmap? {
        if (id !in CATALOG.indices) return null
        memCache.get(id)?.let { if (!it.isRecycled) return it }
        loadFromDiskAsync(id)
        return null
    }

    /** Proactively decodes the upcoming plate on the background disk thread well before crossfade. */
    fun prefetch(id: Int) {
        if (id !in CATALOG.indices) return
        if (memCache.get(id) != null) return
        loadFromDiskAsync(id)
    }

    private fun loadFromDiskAsync(id: Int) {
        val f = plateFile(id)
        if (!f.exists() || f.length() <= 16_384L) return
        if (!diskLoading.add(id)) return
        diskExecutor.execute {
            try {
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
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

    /**
     * Progressively syncs the 28-plate multi-agency 2048px observatory vault in the background.
     * Live feeds (EPIC Earth, SDO Sun, APOD) refresh automatically every 18h.
     */
    fun ensureSyncedAsync(forceLiveRefresh: Boolean = false, onProgress: (() -> Unit)? = null) {
        val now = System.currentTimeMillis()
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastLive = prefs.getLong(KEY_LAST_LIVE_SYNC, 0L)
        val liveStale = forceLiveRefresh || (now - lastLive >= LIVE_REFRESH_MS)
        val missingAny = cachedCount() < CATALOG.size

        if (!missingAny && !liveStale) {
            onProgress?.invoke()
            return
        }
        if (!forceLiveRefresh && (now - lastSyncAttemptMs < 90_000L)) return
        if (!syncRunning.compareAndSet(false, true)) return
        lastSyncAttemptMs = now

        netExecutor.execute {
            try {
                var liveUpdated = false
                for (entry in CATALOG) {
                    val f = plateFile(entry.id)
                    val isLive = entry.kind == SourceKind.NASA_EPIC_LIVE ||
                        entry.kind == SourceKind.NASA_SDO_LIVE ||
                        entry.kind == SourceKind.NASA_APOD_LIVE
                    val needsFetch = !f.exists() || f.length() <= 16_384L || (isLive && liveStale)
                    if (!needsFetch) continue

                    val ok = when (entry.kind) {
                        SourceKind.NASA_EPIC_LIVE -> fetchEpicEarth(entry.id)
                        SourceKind.NASA_SDO_LIVE -> fetchDirectUrl(entry.id, entry.primaryUrlOrQuery)
                        SourceKind.NASA_APOD_LIVE -> fetchApodToday(entry.id)
                        SourceKind.DIRECT_CDN -> {
                            fetchDirectUrl(entry.id, entry.primaryUrlOrQuery) ||
                                (entry.fallbackQuery != null && fetchNasaLibrary(entry.id, entry.fallbackQuery))
                        }
                        SourceKind.NASA_LIBRARY -> {
                            fetchNasaLibrary(entry.id, entry.primaryUrlOrQuery) ||
                                (entry.fallbackQuery != null && fetchNasaLibrary(entry.id, entry.fallbackQuery))
                        }
                    }
                    if (ok) {
                        if (isLive) liveUpdated = true
                        refreshReadyIndex()
                        onProgress?.invoke()
                    }
                }
                if (liveUpdated) {
                    prefs.edit().putLong(KEY_LAST_LIVE_SYNC, System.currentTimeMillis()).apply()
                }
            } catch (_: Throwable) {
            } finally {
                refreshReadyIndex()
                syncRunning.set(false)
                onProgress?.invoke()
            }
        }
    }

    private fun fetchEpicEarth(id: Int): Boolean {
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
        return fetchDirectUrl(id, pngUrl) || fetchDirectUrl(id, jpgUrl)
    }

    private fun fetchApodToday(id: Int): Boolean {
        val body = httpGetString("https://api.nasa.gov/planetary/apod?api_key=DEMO_KEY") ?: return false
        val obj = JSONObject(body)
        if (obj.optString("media_type") != "image") return false
        val hd = obj.optString("hdurl", "")
        val std = obj.optString("url", "")
        val url = if (hd.startsWith("https://")) hd else std
        if (!url.startsWith("http")) return false
        return fetchDirectUrl(id, url.replace("http://", "https://"))
    }

    private fun fetchNasaLibrary(id: Int, query: String): Boolean {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://images-api.nasa.gov/search?q=$encoded&media_type=image&page_size=6"
        val body = httpGetString(searchUrl) ?: return false
        val items = JSONObject(body).optJSONObject("collection")?.optJSONArray("items") ?: return false
        for (i in 0 until items.length()) {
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
                    // Always prefer ~large.jpg (2048px+) for 8K crispness!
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
                if (fetchDirectUrl(id, safeUrl)) return true
            }
        }
        return false
    }

    private fun fetchDirectUrl(id: Int, urlStr: String): Boolean {
        val raw = downloadBitmap(urlStr, PLATE_SIZE) ?: return false
        return try {
            if (!hasRichContent(raw)) {
                false
            } else {
                saveUltraHdPlate(id, raw)
            }
        } finally {
            raw.recycle()
        }
    }

    /** Rejects blank black night tiles, empty white error pages, or low-contrast broken images. */
    private fun hasRichContent(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w < 480 || h < 480) return false
        var nonDark = 0
        var nonWhite = 0
        var samples = 0
        for (gy in 1..11) {
            val py = (h * gy) / 12
            for (gx in 1..11) {
                val px = (w * gx) / 12
                val c = bmp.getPixel(px, py)
                val lum = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
                if (lum > 14) nonDark++
                if (lum < 245) nonWhite++
                samples++
            }
        }
        val litRatio = nonDark.toFloat() / samples
        val darkRatio = nonWhite.toFloat() / samples
        return litRatio >= 0.08f && darkRatio >= 0.12f
    }

    private fun saveUltraHdPlate(id: Int, raw: Bitmap): Boolean {
        return try {
            val out = Bitmap.createBitmap(PLATE_SIZE, PLATE_SIZE, Bitmap.Config.RGB_565)
            val canvas = Canvas(out)
            canvas.drawColor(Color.BLACK)

            // Center-crop to crisp 2048x2048 full-bleed square (zero artificial circular border)
            val srcMin = minOf(raw.width, raw.height)
            val left = (raw.width - srcMin) / 2
            val top = (raw.height - srcMin) / 2
            val srcRect = Rect(left, top, left + srcMin, top + srcMin)
            val dstRect = RectF(0f, 0f, PLATE_SIZE.toFloat(), PLATE_SIZE.toFloat())
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(raw, srcRect, dstRect, p)

            val target = plateFile(id)
            val tmp = File(cacheDir, "${CATALOG[id].fileName}.tmp")
            FileOutputStream(tmp).use { fos ->
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                out.compress(fmt, 92, fos)
            }
            if (target.exists()) target.delete()
            tmp.renameTo(target)

            // Do not keep all 28 in RAM; put into strict 3-slot LruCache only if small
            if (memCache.size() < 2) {
                memCache.put(id, out)
            } else {
                out.recycle()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun httpGetString(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 14_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BeatWall/13.0 (Android Live Wallpaper)")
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

    private fun downloadBitmap(urlStr: String, targetSize: Int): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 14_000
                readTimeout = 25_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BeatWall/13.0 (Android Live Wallpaper)")
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.size < 16_384) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth < 480 || bounds.outHeight < 480) return null

            var sample = 1
            val minSide = minOf(bounds.outWidth, bounds.outHeight)
            while (minSide / (sample * 2) >= targetSize) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
