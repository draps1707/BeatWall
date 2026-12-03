package com.beatwall.lyrics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BeatWall v12.8 — Real NASA Public-Domain Imagery Pipeline
 *
 * Fetches, circularly radial-feathers (zero square edges on OLED black), and locally caches
 * 7 authentic NASA spacecraft & telescope plates in WebP format (~1.5-2.5 MB total disk),
 * while keeping at most 4 decoded 1024x1024 plates (~16 MB max) in RAM at any instant:
 *   0: Live NASA GIBS VIIRS Satellite over user's exact coordinates (daily refresh)
 *   1: Live NASA DSCOVR EPIC Full-Disc Earth from 1M miles away (daily refresh)
 *   2: NASA Cassini Saturn & Rings (permanent cache)
 *   3: NASA JWST Carina Nebula — Cosmic Cliffs (permanent cache)
 *   4: NASA Hubble Whirlpool Spiral Galaxy M51 (permanent cache)
 *   5: NASA JWST First Deep Field SMACS 0723 (permanent cache)
 *   6: NASA Hubble Ultra Deep Field / Cosmic Clusters (permanent cache)
 */
class NasaCosmicAssetManager private constructor(private val appContext: Context) {

    companion object {
        const val NASA_PLATE_COUNT = 7
        private const val PLATE_SIZE = 1024
        private const val LIVE_REFRESH_MS = 24L * 60L * 60L * 1000L
        private const val PREFS_NAME = "beatwall_nasa_cache"
        private const val KEY_LAST_LIVE_SYNC = "last_live_earth_sync_ms"

        @Volatile
        private var instance: NasaCosmicAssetManager? = null

        fun getInstance(context: Context): NasaCosmicAssetManager {
            return instance ?: synchronized(this) {
                instance ?: NasaCosmicAssetManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val cacheDir = File(appContext.filesDir, "nasa_cosmic").apply { mkdirs() }
    private val fileNames = arrayOf(
        "nasa_0_gibs.webp",
        "nasa_1_epic.webp",
        "nasa_2_saturn.webp",
        "nasa_3_nebula.webp",
        "nasa_4_galaxy.webp",
        "nasa_5_deepfield.webp",
        "nasa_6_cluster.webp"
    )

    // Strict 4-slot RAM cache (~16 MB peak RAM for 4 x 1024x1024 ARGB_8888 bitmaps)
    private val memCache = object : LruCache<Int, Bitmap>(4) {}
    private val diskLoading = ConcurrentHashMap.newKeySet<Int>()
    private val diskExecutor = Executors.newSingleThreadExecutor()
    private val netExecutor = Executors.newSingleThreadExecutor()
    private val syncRunning = AtomicBoolean(false)

    @Volatile
    private var lastSyncAttemptMs = 0L

    private fun plateFile(index: Int): File = File(cacheDir, fileNames[index])

    /** Number of NASA plates currently cached on disk (0..7). */
    fun cachedCount(): Int {
        var count = 0
        for (i in 0 until NASA_PLATE_COUNT) {
            val f = plateFile(i)
            if (f.exists() && f.length() > 4096L) count++
        }
        return count
    }

    /** Non-blocking lookup for the render thread. Triggers async disk load if cached on disk. */
    fun getPlate(index: Int): Bitmap? {
        if (index !in 0 until NASA_PLATE_COUNT) return null
        memCache.get(index)?.let { if (!it.isRecycled) return it }
        loadFromDiskAsync(index)
        return null
    }

    /** Proactively warm adjacent plates in RAM ahead of the zoom camera. */
    fun prefetchAround(centerIndex: Int, totalRealms: Int) {
        for (delta in -1..1) {
            val idx = ((centerIndex + delta) % totalRealms + totalRealms) % totalRealms
            if (idx in 0 until NASA_PLATE_COUNT && memCache.get(idx) == null) {
                loadFromDiskAsync(idx)
            }
        }
    }

    private fun loadFromDiskAsync(index: Int) {
        val f = plateFile(index)
        if (!f.exists() || f.length() <= 4096L) return
        if (!diskLoading.add(index)) return
        diskExecutor.execute {
            try {
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp = BitmapFactory.decodeFile(f.absolutePath, opts)
                if (bmp != null) {
                    memCache.put(index, bmp)
                }
            } catch (_: Throwable) {
            } finally {
                diskLoading.remove(index)
            }
        }
    }

    /**
     * Ensures all 7 NASA plates are cached on disk, and refreshes live Earth (GIBS + EPIC)
     * if >24 hours old. Safe to call repeatedly; throttled and non-blocking.
     */
    fun ensureSyncedAsync(forceLiveRefresh: Boolean = false, onProgress: (() -> Unit)? = null) {
        val now = System.currentTimeMillis()
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastLive = prefs.getLong(KEY_LAST_LIVE_SYNC, 0L)
        val liveStale = forceLiveRefresh || (now - lastLive >= LIVE_REFRESH_MS)
        val missingAny = cachedCount() < NASA_PLATE_COUNT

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
                // 0: Live NASA GIBS VIIRS satellite centered on user's saved city coordinates
                if (liveStale || !plateFile(0).exists()) {
                    if (fetchGibsSatellitePlate()) {
                        liveUpdated = true
                        onProgress?.invoke()
                    }
                }
                // 1: Live NASA DSCOVR EPIC full-disc Earth from L1 Lagrange point
                if (liveStale || !plateFile(1).exists()) {
                    if (fetchEpicEarthPlate()) {
                        liveUpdated = true
                        onProgress?.invoke()
                    }
                }
                if (liveUpdated) {
                    prefs.edit().putLong(KEY_LAST_LIVE_SYNC, System.currentTimeMillis()).apply()
                }

                // 2..6: Permanent public-domain NASA Image & Video Library deep-space masterpieces
                val queries = arrayOf(
                    2 to arrayOf("Saturn Cassini natural color rings", "Saturn rings Cassini"),
                    3 to arrayOf("Carina Nebula Webb Cosmic Cliffs", "Carina Nebula Hubble"),
                    4 to arrayOf("Whirlpool Galaxy M51 Hubble", "Andromeda Galaxy Hubble"),
                    5 to arrayOf("Webb First Deep Field SMACS 0723", "Webb Deep Field galaxies"),
                    6 to arrayOf("Hubble Ultra Deep Field galaxies", "galaxy cluster Hubble deep")
                )
                for ((idx, qList) in queries) {
                    if (!plateFile(idx).exists() || plateFile(idx).length() <= 4096L) {
                        for (q in qList) {
                            if (fetchNasaLibraryPlate(idx, q)) {
                                onProgress?.invoke()
                                break
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                syncRunning.set(false)
                onProgress?.invoke()
            }
        }
    }

    private fun fetchGibsSatellitePlate(): Boolean {
        val loc = LocationStore.load(appContext)
        val lat = loc.lat.coerceIn(-75.0, 75.0)
        val lon = loc.lon.coerceIn(-165.0, 165.0)
        val span = 8.5
        val minLat = (lat - span).coerceAtLeast(-85.0)
        val maxLat = (lat + span).coerceAtMost(85.0)
        val minLon = (lon - span).coerceAtLeast(-180.0)
        val maxLon = (lon + span).coerceAtMost(180.0)

        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        // Try yesterday first (full global pass), then 2 days ago
        for (daysBack in 1..2) {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.add(Calendar.DAY_OF_YEAR, -daysBack)
            val dateStr = fmt.format(cal.time)
            val url = "https://gibs.earthdata.nasa.gov/wms/epsg4326/best/wms.cgi" +
                "?SERVICE=WMS&REQUEST=GetMap&VERSION=1.3.0" +
                "&LAYERS=VIIRS_SNPP_CorrectedReflectance_TrueColor" +
                "&FORMAT=image/jpeg&TRANSPARENT=false" +
                "&WIDTH=1024&HEIGHT=1024&CRS=EPSG:4326" +
                "&BBOX=$minLat,$minLon,$maxLat,$maxLon&TIME=$dateStr"
            val raw = downloadBitmap(url, PLATE_SIZE) ?: continue
            val saved = saveFeatheredPlate(0, raw, innerOpaqueRatio = 0.50f)
            raw.recycle()
            if (saved) return true
        }
        return false
    }

    private fun fetchEpicEarthPlate(): Boolean {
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
        // Official NASA DSCOVR EPIC archive (no key, no rate limit)
        val jpgUrl = "https://epic.gsfc.nasa.gov/archive/natural/$yyyy/$mm/$dd/jpg/$imgName.jpg"
        val pngUrl = "https://epic.gsfc.nasa.gov/archive/natural/$yyyy/$mm/$dd/png/$imgName.png"
        val raw = downloadBitmap(jpgUrl, PLATE_SIZE) ?: downloadBitmap(pngUrl, PLATE_SIZE) ?: return false
        val saved = saveFeatheredPlate(1, raw, innerOpaqueRatio = 0.64f)
        raw.recycle()
        return saved
    }

    private fun fetchNasaLibraryPlate(index: Int, query: String): Boolean {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://images-api.nasa.gov/search?q=$encoded&media_type=image&page_size=5"
        val body = httpGetString(searchUrl) ?: return false
        val items = JSONObject(body).optJSONObject("collection")?.optJSONArray("items") ?: return false
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            var bestImgUrl: String? = null
            // Inspect asset manifest for crisp ~medium.jpg or ~large.jpg (never huge ~orig.tif)
            val manifestUrl = item.optString("href", "")
            if (manifestUrl.startsWith("https://")) {
                val manifestStr = httpGetString(manifestUrl)
                if (manifestStr != null) {
                    val urls = JSONArray(manifestStr)
                    var mediumUrl: String? = null
                    var largeUrl: String? = null
                    var smallUrl: String? = null
                    for (j in 0 until urls.length()) {
                        val u = urls.optString(j, "")
                        val low = u.lowercase(Locale.US)
                        if (!low.endsWith(".jpg") && !low.endsWith(".jpeg") && !low.endsWith(".png")) continue
                        when {
                            low.contains("~medium") -> mediumUrl = u
                            low.contains("~large") -> largeUrl = u
                            low.contains("~small") -> smallUrl = u
                        }
                    }
                    bestImgUrl = mediumUrl ?: largeUrl ?: smallUrl
                }
            }
            if (bestImgUrl == null) {
                val links = item.optJSONArray("links")
                if (links != null && links.length() > 0) {
                    bestImgUrl = links.optJSONObject(0)?.optString("href", null)
                }
            }
            if (bestImgUrl != null && bestImgUrl.startsWith("http")) {
                val safeUrl = bestImgUrl.replace("http://", "https://").replace(" ", "%20")
                val raw = downloadBitmap(safeUrl, PLATE_SIZE) ?: continue
                val saved = saveFeatheredPlate(index, raw, innerOpaqueRatio = 0.52f)
                raw.recycle()
                if (saved) return true
            }
        }
        return false
    }

    private fun saveFeatheredPlate(index: Int, raw: Bitmap, innerOpaqueRatio: Float): Boolean {
        return try {
            val out = Bitmap.createBitmap(PLATE_SIZE, PLATE_SIZE, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)

            // Center-crop source into 1024x1024 square
            val srcMin = minOf(raw.width, raw.height)
            val left = (raw.width - srcMin) / 2
            val top = (raw.height - srcMin) / 2
            val srcRect = Rect(left, top, left + srcMin, top + srcMin)
            val dstRect = RectF(0f, 0f, PLATE_SIZE.toFloat(), PLATE_SIZE.toFloat())
            val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(raw, srcRect, dstRect, drawPaint)

            // Bake circular radial alpha-feather so plate melts seamlessly into pitch-black OLED space
            val half = PLATE_SIZE * 0.5f
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                shader = RadialGradient(
                    half, half, half,
                    intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0x88FFFFFF.toInt(), 0x00FFFFFF),
                    floatArrayOf(0.0f, innerOpaqueRatio, (innerOpaqueRatio + 0.96f) * 0.5f, 0.98f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, PLATE_SIZE.toFloat(), PLATE_SIZE.toFloat(), maskPaint)

            // Atomic write to disk as alpha-preserving WebP
            val target = plateFile(index)
            val tmp = File(cacheDir, "${fileNames[index]}.tmp")
            FileOutputStream(tmp).use { fos ->
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                out.compress(fmt, 90, fos)
            }
            if (target.exists()) target.delete()
            tmp.renameTo(target)

            // Place freshly baked plate straight into RAM cache
            memCache.put(index, out)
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
                setRequestProperty("User-Agent", "BeatWall/12.8 (Android Live Wallpaper)")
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
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BeatWall/12.8 (Android Live Wallpaper)")
            }
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.size < 4096) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            val minSide = minOf(bounds.outWidth, bounds.outHeight)
            while (minSide / (sample * 2) >= targetSize) {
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
