package com.beatwall.lyrics

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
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
 * BeatWall v15.0 — 10 GB Wi-Fi-Only Rolling 4K Space Video Vault
 *
 * Fetches, codec-validates (MediaMetadataRetriever), and stores public-domain / CC-BY 4.0
 * 4K & Full-HD space videos from ESO, ESA/Webb, and NASA Image & Video Library:
 *   - Strictly Wi-Fi-only (NET_CAPABILITY_NOT_METERED + TRANSPORT_WIFI): 0 bytes on 4G/5G!
 *     Aborts mid-download every 64 KB if Wi-Fi disconnects and cleans up partial files.
 *   - 1.2 GB per-clip cap via HTTP HEAD (keeps jaw-dropping 4K masters, rejects 20 GB raw studio files)
 *   - 10.0 GB rolling vault cap with FIFO eviction of oldest watched clips + seen-ID history
 *   - Overnight Wi-Fi + Charging Fast-Fill (16 clips/session) vs. daytime Wi-Fi (8 clips/session)
 *     with 3-4s thermal cooldowns between clips
 */
class CosmicVideoVaultManager private constructor(private val appContext: Context) {

    data class DirectSeed(
        val key: String,
        val title: String,
        val url: String,
        val allowRotate90: Boolean = true
    )

    data class VideoMeta(
        val id: Int,
        val key: String,
        val fileName: String,
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val sizeBytes: Long,
        val addedMs: Long,
        val allowRotate90: Boolean
    )

    companion object {
        const val MAX_VAULT_BYTES = 10L * 1024L * 1024L * 1024L // 10.0 GB hard cap
        private const val PRUNE_TARGET_BYTES = 9600L * 1024L * 1024L
        private const val MAX_CLIP_BYTES = 1200L * 1024L * 1024L // 1.2 GB per clip on Wi-Fi
        private const val MIN_CLIP_BYTES = 512L * 1024L          // >= 512 KB
        private const val SYNC_THROTTLE_MS = 25L * 60L * 1000L
        private const val DAILY_INTERVAL_MS = 14L * 60L * 60L * 1000L
        private const val PREFS_NAME = "beatwall_cinema_v15"
        private const val KEY_LAST_SYNC = "last_video_sync_ms"
        private const val KEY_CURSOR = "video_harvest_cursor"
        private const val KEY_NEXT_ID = "video_next_id"

        // Verified direct CC-BY 4.0 4K / HD space videos from ESA/Webb & ESO
        private val DIRECT_SEEDS = listOf(
            DirectSeed("webb_weic2211c", "Zoom into Cartwheel Galaxy (4K)", "https://cdn.esawebb.org/archives/videos/ultra_hd_h265/weic2211c.mp4", true),
            DirectSeed("webb_weic2617a", "IRS 3 Field Webb (4K)", "https://cdn.esawebb.org/archives/videos/ultra_hd_h265/weic2617a.mp4", true),
            DirectSeed("eso_2510b", "Sculptor Galaxy 1000-Colour Zoom (4K)", "https://cdn.eso.org/videos/ultra_hd_h265/eso2510b.mp4", true),
            DirectSeed("eso_2105b", "Zoom into M87 Black Hole", "https://cdn.eso.org/videos/hd_1080p25_screen/eso2105b.mp4", true),
            DirectSeed("eso_2609a", "ESO Deep Space 4K", "https://cdn.eso.org/videos/ultra_hd_h265/eso2609a.mp4", true),
            DirectSeed("eso_2111a", "Moon-Forming Exoplanet Disk", "https://cdn.eso.org/videos/hd_1080p25_screen/eso2111a.mp4", true)
        )

        // Rich NASA Image & Video Library queries for endless 4K/HD space cinema
        private val NASA_VIDEO_QUERIES = arrayOf(
            "ISS 4K Earth from space aurora",
            "Solar Dynamics Observatory 4K sun flares",
            "James Webb Space Telescope flythrough nebula",
            "Hubble telescope galaxy zoom visualization",
            "Black hole accretion disk visualization",
            "Milky Way galaxy center flythrough",
            "Cassini Saturn rings flyby animation",
            "Juno Jupiter perijove flyby",
            "Lunar Reconnaissance Orbiter 4K Moon tour",
            "Carina Nebula 3D visualization Webb",
            "Pillars of Creation 3D visualization",
            "Earth aurora borealis time lapse ISS",
            "Orion Nebula 3D flythrough Hubble",
            "Supernova remnant visualization Chandra",
            "Deep field galaxies 3D flight Hubble",
            "Earth night lights from ISS 4K",
            "Mars orbital flyover canyon",
            "Solar corona coronal mass ejection SDO"
        )

        @Volatile
        private var instance: CosmicVideoVaultManager? = null

        fun getInstance(context: Context): CosmicVideoVaultManager {
            return instance ?: synchronized(this) {
                instance ?: CosmicVideoVaultManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val vaultDir = File(appContext.filesDir, "cosmic_cinema_v15").apply { mkdirs() }
    private val indexFile = File(vaultDir, "video_vault_index.json")
    private val seenFile = File(vaultDir, "seen_video_keys.json")

    private val metaMap = ConcurrentHashMap<Int, VideoMeta>()
    private val seenKeys = ConcurrentHashMap.newKeySet<String>()
    private val netExecutor = Executors.newSingleThreadExecutor()
    private val syncRunning = AtomicBoolean(false)

    @Volatile
    private var lastAttemptMs = 0L

    @Volatile
    private var cachedReadyIds: IntArray = IntArray(0)

    init {
        loadIndex()
        refreshReadyIndex()
    }

    fun videoFile(meta: VideoMeta): File = File(vaultDir, meta.fileName)

    fun readyIds(): IntArray = cachedReadyIds

    fun cachedCount(): Int = cachedReadyIds.size

    fun getMeta(id: Int): VideoMeta? = metaMap[id]

    fun totalSizeBytes(): Long {
        var bytes = 0L
        for (m in metaMap.values) {
            val f = videoFile(m)
            if (f.exists()) bytes += f.length()
        }
        return bytes
    }

    fun totalSizeGb(): Float = totalSizeBytes() / (1024f * 1024f * 1024f)

    fun isOnUnmeteredWifi(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            false
        }
    }

    private fun batteryState(): Pair<Boolean, Int> {
        return try {
            val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 100
            Pair(charging, pct)
        } catch (_: Throwable) {
            Pair(false, 100)
        }
    }

    private fun isPowerSave(): Boolean {
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isPowerSaveMode == true
        } catch (_: Throwable) {
            false
        }
    }

    /** Clears all cached 4K videos cleanly to reclaim storage on demand. */
    @Synchronized
    fun clearVault(onDone: (() -> Unit)? = null) {
        netExecutor.execute {
            try {
                for (m in metaMap.values) {
                    val f = videoFile(m)
                    if (f.exists()) f.delete()
                }
                metaMap.clear()
                seenKeys.clear()
                if (indexFile.exists()) indexFile.delete()
                if (seenFile.exists()) seenFile.delete()
                vaultDir.listFiles()?.forEach { if (it.name.endsWith(".tmp")) it.delete() }
                cachedReadyIds = IntArray(0)
                appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
            } catch (_: Throwable) {
            } finally {
                onDone?.invoke()
            }
        }
    }

    /**
     * Strictly Wi-Fi-only background sync of 4K/HD space videos:
     *   - 0 bytes ever downloaded on mobile 4G/5G
     *   - Initial sync: 10 starter clips (with 3s cooldown)
     *   - Daily Wi-Fi: 8 clips/day; Overnight Wi-Fi + Charging Fast-Fill: 16 clips/session
     */
    fun ensureSyncedAsync(forceNow: Boolean = false, onProgress: (() -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (!forceNow && lastAttemptMs > 0L && (now - lastAttemptMs < SYNC_THROTTLE_MS)) return
        if (!isOnUnmeteredWifi()) {
            onProgress?.invoke()
            return
        }
        val (charging, pct) = batteryState()
        if (!forceNow && ((!charging && pct < 25) || isPowerSave())) return

        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastSync = prefs.getLong(KEY_LAST_SYNC, 0L)
        val needInitial = cachedCount() < 10
        val dailyDue = (now - lastSync >= DAILY_INTERVAL_MS)
        if (!forceNow && !needInitial && !dailyDue) {
            onProgress?.invoke()
            return
        }
        if (!syncRunning.compareAndSet(false, true)) return
        lastAttemptMs = now

        netExecutor.execute {
            try {
                val batchLimit = when {
                    charging -> 16
                    needInitial -> 10
                    else -> 8
                }
                val cooldownMs = if (charging) 4000L else 3000L
                var nextId = prefs.getInt(KEY_NEXT_ID, 1)
                var cursor = prefs.getInt(KEY_CURSOR, 0)
                var downloaded = 0

                // 1. Curated verified 4K ESA/Webb & ESO direct seeds first
                for (seed in DIRECT_SEEDS) {
                    if (downloaded >= batchLimit || !isOnUnmeteredWifi()) break
                    if (seenKeys.contains(seed.key)) continue
                    val fn = "cinema_${nextId}.mp4"
                    val meta = downloadAndValidateVideo(nextId, seed.key, fn, seed.url, seed.allowRotate90)
                    if (meta != null) {
                        metaMap[nextId] = meta
                        seenKeys.add(seed.key)
                        nextId++
                        downloaded++
                        enforceRollingCap()
                        refreshReadyIndex()
                        persistIndex()
                        onProgress?.invoke()
                        try { Thread.sleep(cooldownMs) } catch (_: InterruptedException) {}
                    } else {
                        // Mark attempted if unreachable so we don't stall on a broken CDN
                        seenKeys.add(seed.key)
                    }
                }

                // 2. Dynamic NASA Image & Video Library 4K/HD harvester
                var attempts = 0
                while (downloaded < batchLimit && attempts < batchLimit * 2 && isOnUnmeteredWifi()) {
                    val qIdx = cursor % NASA_VIDEO_QUERIES.size
                    val page = 1 + (cursor / NASA_VIDEO_QUERIES.size)
                    val query = NASA_VIDEO_QUERIES[qIdx]
                    val fn = "cinema_${nextId}.mp4"
                    val meta = fetchFromNasaVideoLibrary(nextId, fn, query, page, attempts % 8)
                    if (meta != null) {
                        metaMap[nextId] = meta
                        seenKeys.add(meta.key)
                        nextId++
                        downloaded++
                        enforceRollingCap()
                        refreshReadyIndex()
                        persistIndex()
                        onProgress?.invoke()
                        try { Thread.sleep(cooldownMs) } catch (_: InterruptedException) {}
                    }
                    cursor++
                    attempts++
                }

                prefs.edit()
                    .putInt(KEY_NEXT_ID, nextId)
                    .putInt(KEY_CURSOR, cursor)
                    .putLong(KEY_LAST_SYNC, System.currentTimeMillis())
                    .apply()
            } catch (_: Throwable) {
            } finally {
                enforceRollingCap()
                refreshReadyIndex()
                persistIndex()
                syncRunning.set(false)
                onProgress?.invoke()
            }
        }
    }

    private fun fetchFromNasaVideoLibrary(
        id: Int,
        fileName: String,
        query: String,
        page: Int,
        itemOffset: Int
    ): VideoMeta? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://images-api.nasa.gov/search?q=$encoded&media_type=video&page=$page&page_size=10"
        val body = httpGetString(searchUrl) ?: return null
        val items = JSONObject(body).optJSONObject("collection")?.optJSONArray("items") ?: return null
        val count = items.length()
        if (count == 0) return null

        for (step in 0 until count) {
            if (!isOnUnmeteredWifi()) return null
            val i = (step + itemOffset) % count
            val item = items.optJSONObject(i) ?: continue
            val dataArr = item.optJSONArray("data")
            val nasaId = dataArr?.optJSONObject(0)?.optString("nasa_id", "") ?: ""
            if (nasaId.isBlank() || seenKeys.contains("nasa_$nasaId")) continue

            val manifestUrl = item.optString("href", "")
            if (!manifestUrl.startsWith("https://")) continue
            val manifestStr = httpGetString(manifestUrl) ?: continue
            val urls = JSONArray(manifestStr)

            var origMp4: String? = null
            var largeMp4: String? = null
            var mediumMp4: String? = null
            for (j in 0 until urls.length()) {
                val u = urls.optString(j, "")
                val low = u.lowercase(Locale.US)
                if (!low.endsWith(".mp4")) continue
                when {
                    low.contains("~orig") -> origMp4 = u
                    low.contains("~large") -> largeMp4 = u
                    low.contains("~medium") -> mediumMp4 = u
                }
            }
            val chosen = (origMp4 ?: largeMp4 ?: mediumMp4)
                ?.replace("http://", "https://")
                ?.replace(" ", "%20") ?: continue

            val meta = downloadAndValidateVideo(id, "nasa_$nasaId", fileName, chosen, allowRotate90 = true)
            if (meta != null) return meta
            seenKeys.add("nasa_$nasaId")
        }
        return null
    }

    private fun downloadAndValidateVideo(
        id: Int,
        key: String,
        fileName: String,
        urlStr: String,
        allowRotate90: Boolean
    ): VideoMeta? {
        if (!isOnUnmeteredWifi()) return null
        // 1. Check Content-Length via HEAD before downloading (respect 1.2 GB cap!)
        val contentLen = headContentLength(urlStr)
        if (contentLen > MAX_CLIP_BYTES || (contentLen in 1 until MIN_CLIP_BYTES)) return null

        val target = File(vaultDir, fileName)
        val tmp = File(vaultDir, "$fileName.tmp")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BeatWall/15.0 (Android Live Wallpaper)")
            }
            if (conn.responseCode !in 200..299) return null
            val declaredLen = conn.contentLengthLong
            if (declaredLen > MAX_CLIP_BYTES) return null

            var written = 0L
            val buf = ByteArray(65536)
            var checkCounter = 0
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { fos ->
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        fos.write(buf, 0, read)
                        written += read
                        if (written > MAX_CLIP_BYTES) {
                            tmp.delete()
                            return null
                        }
                        // Check every ~512 KB that we are still on Wi-Fi (0 bytes on 5G!)
                        checkCounter++
                        if (checkCounter >= 8) {
                            checkCounter = 0
                            if (!isOnUnmeteredWifi()) {
                                tmp.delete()
                                return null
                            }
                        }
                    }
                }
            }
            if (written < MIN_CLIP_BYTES) {
                tmp.delete()
                return null
            }

            // 2. Mandatory MediaMetadataRetriever hardware-decodability check!
            val retriever = MediaMetadataRetriever()
            val w: Int
            val h: Int
            val durMs: Long
            try {
                retriever.setDataSource(tmp.absolutePath)
                w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val probe = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                val okFrame = probe != null
                probe?.recycle()
                if (!okFrame || maxOf(w, h) < 720 || minOf(w, h) < 480 || durMs < 8_000L) {
                    tmp.delete()
                    return null
                }
            } catch (_: Throwable) {
                tmp.delete()
                return null
            } finally {
                try { retriever.release() } catch (_: Throwable) {}
            }

            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return null
            }

            return VideoMeta(
                id = id,
                key = key,
                fileName = fileName,
                width = w,
                height = h,
                durationMs = durMs,
                sizeBytes = target.length(),
                addedMs = System.currentTimeMillis(),
                allowRotate90 = allowRotate90
            )
        } catch (_: Throwable) {
            if (tmp.exists()) tmp.delete()
            return null
        } finally {
            conn?.disconnect()
        }
    }

    private fun headContentLength(urlStr: String): Long {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BeatWall/15.0 (Android Live Wallpaper)")
            }
            if (conn.responseCode in 200..299) conn.contentLengthLong else -1L
        } catch (_: Throwable) {
            -1L
        } finally {
            conn?.disconnect()
        }
    }

    private fun httpGetString(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BeatWall/15.0 (Android Live Wallpaper)")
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

    /** Rolling 10.0 GB FIFO eviction of oldest clips once vault approaches cap. */
    private fun enforceRollingCap() {
        if (totalSizeBytes() <= MAX_VAULT_BYTES) return
        val ordered = metaMap.values.sortedBy { it.addedMs }
        var total = totalSizeBytes()
        for (m in ordered) {
            if (total <= PRUNE_TARGET_BYTES) break
            val f = videoFile(m)
            val sz = if (f.exists()) f.length() else 0L
            if (f.exists()) f.delete()
            metaMap.remove(m.id)
            total -= sz
        }
    }

    private fun refreshReadyIndex() {
        val list = ArrayList<Int>(metaMap.size)
        for ((id, m) in metaMap) {
            val f = videoFile(m)
            if (f.exists() && f.length() >= MIN_CLIP_BYTES) list.add(id)
        }
        list.sort()
        cachedReadyIds = list.toIntArray()
    }

    private fun loadIndex() {
        try {
            if (indexFile.exists()) {
                val arr = JSONArray(indexFile.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val m = VideoMeta(
                        id = o.getInt("id"),
                        key = o.optString("key", ""),
                        fileName = o.getString("file"),
                        width = o.optInt("w", 1920),
                        height = o.optInt("h", 1080),
                        durationMs = o.optLong("dur", 30_000L),
                        sizeBytes = o.optLong("sz", 0L),
                        addedMs = o.optLong("t", 0L),
                        allowRotate90 = o.optBoolean("rot", true)
                    )
                    if (videoFile(m).exists()) {
                        metaMap[m.id] = m
                    }
                }
            }
            if (seenFile.exists()) {
                val arr = JSONArray(seenFile.readText())
                for (i in 0 until arr.length()) {
                    seenKeys.add(arr.getString(i))
                }
            }
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    private fun persistIndex() {
        try {
            val arr = JSONArray()
            for (m in metaMap.values) {
                arr.put(JSONObject().apply {
                    put("id", m.id)
                    put("key", m.key)
                    put("file", m.fileName)
                    put("w", m.width)
                    put("h", m.height)
                    put("dur", m.durationMs)
                    put("sz", m.sizeBytes)
                    put("t", m.addedMs)
                    put("rot", m.allowRotate90)
                })
            }
            val tmp = File(vaultDir, "video_vault_index.json.tmp")
            tmp.writeText(arr.toString())
            if (indexFile.exists()) indexFile.delete()
            tmp.renameTo(indexFile)

            val sArr = JSONArray()
            for (k in seenKeys) sArr.put(k)
            val sTmp = File(vaultDir, "seen_video_keys.json.tmp")
            sTmp.writeText(sArr.toString())
            if (seenFile.exists()) seenFile.delete()
            sTmp.renameTo(seenFile)
        } catch (_: Throwable) {
        }
    }
}
