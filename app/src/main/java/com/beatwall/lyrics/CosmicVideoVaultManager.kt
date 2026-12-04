package com.beatwall.lyrics

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.os.StatFs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BeatWall v15.1 — 15 GB Overnight Wi-Fi-Only 4K Space Cinema Vault
 *
 * - 15.0 GB storage limit with NO 1.2 GB cap (4.0 GB single-file .mp4 sanity cap to skip 20 GB raw studio .mov)
 * - Strictly Wi-Fi-only (NET_CAPABILITY_NOT_METERED + TRANSPORT_WIFI): 0 bytes ever on 4G/5G!
 * - Zero daytime auto-downloads once vault has clips (overnight JobScheduler while charging + Wi-Fi,
 *   plus manual one-tap "Fill Today's Vault (Wi-Fi)" & "Stop Sync" in MainActivity)
 * - Safe Nightly Swap-Purge: purges yesterday's UNPINNED videos ONLY after >= 3 fresh clips succeed
 * - Strict text/logo/news title filter (no ESOcast episodes, interviews, or briefings)
 * - Pin (★ Keep Forever) & Banish (✕ Delete & Never Download Again) per-clip management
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
        val title: String,
        val fileName: String,
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val sizeBytes: Long,
        val addedMs: Long,
        val allowRotate90: Boolean,
        val pinned: Boolean = false
    )

    companion object {
        const val MAX_VAULT_BYTES = 15L * 1024L * 1024L * 1024L // 15.0 GB cap
        private const val PRUNE_TARGET_BYTES = 14_400L * 1024L * 1024L
        private const val MAX_CLIP_BYTES = 4096L * 1024L * 1024L // 4.0 GB .mp4 sanity ceiling (no 1.2 GB cap!)
        private const val MIN_CLIP_BYTES = 512L * 1024L
        private const val MIN_DEVICE_FREE_BYTES = 3L * 1024L * 1024L * 1024L // 3 GB phone safety floor
        private const val PREFS_NAME = "beatwall_cinema_v15"
        private const val KEY_LAST_SYNC_MS = "last_video_sync_ms"
        private const val KEY_LAST_SYNC_COUNT = "last_video_sync_count"
        private const val KEY_CURSOR = "video_harvest_cursor"
        private const val KEY_NEXT_ID = "video_next_id"

        // Verified pure, text-free, logo-free CC-BY 4.0 4K/HD space cinema seeds (eso2111a removed!)
        private val DIRECT_SEEDS = listOf(
            DirectSeed("webb_weic2211c", "Zoom into Cartwheel Galaxy (ESA/Webb)", "https://cdn.esawebb.org/archives/videos/ultra_hd_h265/weic2211c.mp4", true),
            DirectSeed("webb_weic2617a", "IRS 3 Deep Field (ESA/Webb)", "https://cdn.esawebb.org/archives/videos/ultra_hd_h265/weic2617a.mp4", true),
            DirectSeed("eso_2510b", "Sculptor Galaxy 1000-Colour Zoom (ESO)", "https://cdn.eso.org/videos/ultra_hd_h265/eso2510b.mp4", true),
            DirectSeed("eso_2105b", "Zoom into M87 Black Hole (ESO)", "https://cdn.eso.org/videos/hd_1080p25_screen/eso2105b.mp4", true),
            DirectSeed("eso_2609a", "ESO Deep Cosmos 4K (ESO)", "https://cdn.eso.org/videos/ultra_hd_h265/eso2609a.mp4", true)
        )

        // Curated pure-visual NASA space cinema queries
        private val NASA_VIDEO_QUERIES = arrayOf(
            "ISS 4K Earth from space time lapse",
            "Aurora borealis 4K ISS time lapse",
            "Solar Dynamics Observatory 4K sun corona",
            "James Webb Space Telescope visualization flythrough",
            "Hubble galaxy zoom visualization",
            "Black hole accretion disk simulation",
            "Milky Way galactic center visualization",
            "Cassini Saturn rings flyby visualization",
            "Juno Jupiter perijove flyby",
            "Lunar Reconnaissance Orbiter Moon 4K tour",
            "Carina Nebula 3D flythrough Webb",
            "Pillars of Creation 3D visualization",
            "Orion Nebula 3D flythrough Hubble",
            "Supernova remnant 3D visualization",
            "Hubble Ultra Deep Field 3D flight",
            "Earth at night city lights ISS 4K",
            "Mars orbital flyover canyon visualization",
            "Solar flare coronal mass ejection SDO 4K",
            "Crab Nebula 3D visualization Hubble",
            "Ring Nebula visualization Webb",
            "Helix Nebula zoom Hubble",
            "Andromeda Galaxy pan Hubble",
            "Whirlpool Galaxy M51 visualization",
            "Sombrero Galaxy visualization Hubble",
            "Jupiter aurora Hubble visualization",
            "Saturn Cassini grand finale flyby",
            "Earth night ocean currents NASA SVS",
            "Exoplanet transit animation NASA"
        )

        // Strict filter rejecting narrated news, interviews, briefings, and subtitle-heavy episodes
        private val REJECT_WORDS = arrayOf(
            "episode", "esocast", "interview", "briefing", "press ", "conference",
            "podcast", "news", "lecture", "panel", "q&a", "talk", "explainer",
            "narrated", "subtitle", "caption", "report", "documentary", "webinar",
            "launch coverage", "meet the", "behind the", "nasa+", "live stream",
            "highlights", "weekly", "profile", "speech", "remarks", "hearing",
            "astronauts answer", "media", "teleconference", "panelist"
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
    private val bannedFile = File(vaultDir, "banned_video_keys.json")

    private val metaMap = ConcurrentHashMap<Int, VideoMeta>()
    private val seenKeys = ConcurrentHashMap.newKeySet<String>()
    private val bannedKeys = ConcurrentHashMap.newKeySet<String>()
    private val netExecutor = Executors.newSingleThreadExecutor()
    private val syncRunning = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    @Volatile
    private var cachedReadyIds: IntArray = IntArray(0)

    @Volatile
    private var currentStatusText: String = ""

    @Volatile
    private var requestedPlayNextId: Int = -1

    init {
        loadIndex()
        val legacyEso = metaMap.values.firstOrNull { it.key == "eso_2111a" }
        if (legacyEso != null) {
            banishVideoImmediate(legacyEso.id)
        }
        deduplicateVaultOnInit()
        refreshReadyIndex()
    }

    /** Removes any duplicate video keys already on disk (frees wasted GB from v15.1). */
    private fun deduplicateVaultOnInit() {
        val seenActive = HashSet<String>()
        val ordered = metaMap.values.sortedWith(compareByDescending<VideoMeta> { it.pinned }.thenBy { it.addedMs })
        var removedAny = false
        for (m in ordered) {
            val k = m.key.ifBlank { m.title }
            if (!seenActive.add(k)) {
                metaMap.remove(m.id)
                val f = videoFile(m)
                if (f.exists()) f.delete()
                removedAny = true
            }
        }
        if (removedAny) persistIndex()
    }

    private fun hasActiveKey(key: String): Boolean {
        if (key.isBlank()) return false
        return metaMap.values.any { it.key == key }
    }

    private fun hasEnoughDeviceSpace(): Boolean {
        return try {
            val stat = StatFs(vaultDir.absolutePath)
            stat.availableBytes >= MIN_DEVICE_FREE_BYTES
        } catch (_: Throwable) {
            true
        }
    }

    fun requestPlayNext(id: Int) {
        if (metaMap.containsKey(id)) requestedPlayNextId = id
    }

    fun consumePlayNextId(): Int {
        val id = requestedPlayNextId
        requestedPlayNextId = -1
        return id
    }

    fun videoFile(meta: VideoMeta): File = File(vaultDir, meta.fileName)
    fun readyIds(): IntArray = cachedReadyIds
    fun cachedCount(): Int = cachedReadyIds.size
    fun getMeta(id: Int): VideoMeta? = metaMap[id]
    fun isSyncing(): Boolean = syncRunning.get()
    fun liveStatusText(): String = currentStatusText

    fun listVideosSorted(): List<VideoMeta> {
        return metaMap.values
            .filter { videoFile(it).exists() }
            .sortedWith(compareByDescending<VideoMeta> { it.pinned }.thenByDescending { it.addedMs })
    }

    fun lastSyncSummary(): String {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ms = prefs.getLong(KEY_LAST_SYNC_MS, 0L)
        if (ms <= 0L) return "Not synced yet"
        val fmt = SimpleDateFormat("dd MMM, h:mm a", Locale.getDefault())
        return "Last sync: ${fmt.format(Date(ms))}"
    }

    fun totalSizeBytes(): Long {
        var bytes = 0L
        for (m in metaMap.values) {
            val f = videoFile(m)
            if (f.exists()) bytes += f.length()
        }
        return bytes
    }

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

    fun cancelSync() {
        cancelRequested.set(true)
        if (syncRunning.get()) {
            currentStatusText = "Stopping sync..."
        }
    }

    /** Pin/unpin a favorite video so nightly purges never delete it. */
    fun togglePin(id: Int): Boolean {
        val m = metaMap[id] ?: return false
        val updated = m.copy(pinned = !m.pinned)
        metaMap[id] = updated
        persistIndex()
        return updated.pinned
    }

    /** Deletes a video immediately and permanently blocks its key from ever downloading again. */
    fun banishVideo(id: Int) {
        banishVideoImmediate(id)
    }

    private fun banishVideoImmediate(id: Int) {
        val m = metaMap.remove(id) ?: return
        if (m.key.isNotBlank()) bannedKeys.add(m.key)
        val f = videoFile(m)
        if (f.exists()) f.delete()
        refreshReadyIndex()
        persistIndex()
    }

    /** Clears all unpinned (or all) cached videos cleanly to reclaim storage. */
    @Synchronized
    fun clearVault(onDone: (() -> Unit)? = null) {
        cancelRequested.set(true)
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
     * First-launch starter ONLY when vault is completely empty (fetches 4 starter clips on Wi-Fi).
     * Never downloads during daytime once you already have videos!
     */
    fun ensureStarterIfEmptyAsync(onProgress: (() -> Unit)? = null) {
        if (cachedCount() > 0) return
        if (!isOnUnmeteredWifi()) return
        val (charging, pct) = batteryState()
        if ((!charging && pct < 20) || isPowerSave()) return
        startSyncWorker(
            mode = "starter",
            purgePreviousAfterSuccess = false,
            maxClips = 4,
            cooldownMs = 2500L,
            onProgress = onProgress,
            onComplete = null
        )
    }

    /**
     * Manual one-tap daytime safety button ("Fill Today's Vault (Wi-Fi)").
     * Does NOT wipe existing clips—adds fresh 4K films on Wi-Fi up to 15 GB!
     */
    fun triggerManualDayFillAsync(onProgress: (() -> Unit)? = null) {
        if (!isOnUnmeteredWifi()) {
            currentStatusText = "Connect to Wi-Fi to fill vault (0 bytes on 5G)"
            onProgress?.invoke()
            return
        }
        startSyncWorker(
            mode = "manual",
            purgePreviousAfterSuccess = false,
            maxClips = 12,
            cooldownMs = 2000L,
            onProgress = onProgress,
            onComplete = null
        )
    }

    /**
     * Overnight JobScheduler sync (charging + unmetered Wi-Fi):
     *   - Downloads as many text-free 4K space videos as fit inside 15.0 GB (no 1.2 GB cap!)
     *   - Safe Nightly Swap-Purge: purges yesterday's UNPINNED videos ONLY after >= 3 new clips succeed
     */
    /** Runs one 7.5-min chunk of overnight charging+Wi-Fi sync; returns true if more work remains. */
    fun runOvernightChunkBlocking(maxDurationMs: Long = 450_000L, onProgress: (() -> Unit)? = null): Boolean {
        if (!isOnUnmeteredWifi() || !hasEnoughDeviceSpace()) return false
        val (charging, _) = batteryState()
        if (!charging) return false
        val deadlineMs = System.currentTimeMillis() + maxDurationMs
        executeSyncInternal(
            mode = "overnight",
            purgePreviousAfterSuccess = true,
            maxClips = 80,
            cooldownMs = 2000L,
            deadlineMs = deadlineMs,
            onProgress = onProgress
        )
        return isOnUnmeteredWifi() && hasEnoughDeviceSpace() && totalSizeBytes() < PRUNE_TARGET_BYTES && !cancelRequested.get()
    }

    private fun startSyncWorker(
        mode: String,
        purgePreviousAfterSuccess: Boolean,
        maxClips: Int,
        cooldownMs: Long,
        onProgress: (() -> Unit)?,
        onComplete: (() -> Unit)?
    ) {
        if (!syncRunning.compareAndSet(false, true)) return
        cancelRequested.set(false)
        netExecutor.execute {
            try {
                executeSyncInternalBody(mode, purgePreviousAfterSuccess, maxClips, cooldownMs, Long.MAX_VALUE, onProgress)
            } finally {
                syncRunning.set(false)
                currentStatusText = ""
                onProgress?.invoke()
                onComplete?.invoke()
            }
        }
    }

    private fun executeSyncInternal(
        mode: String,
        purgePreviousAfterSuccess: Boolean,
        maxClips: Int,
        cooldownMs: Long,
        deadlineMs: Long,
        onProgress: (() -> Unit)?
    ) {
        if (!syncRunning.compareAndSet(false, true)) return
        cancelRequested.set(false)
        try {
            executeSyncInternalBody(mode, purgePreviousAfterSuccess, maxClips, cooldownMs, deadlineMs, onProgress)
        } finally {
            syncRunning.set(false)
            currentStatusText = ""
            onProgress?.invoke()
        }
    }

    private fun executeSyncInternalBody(
        mode: String,
        purgePreviousAfterSuccess: Boolean,
        maxClips: Int,
        cooldownMs: Long,
        deadlineMs: Long,
        onProgress: (() -> Unit)?
    ) {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        var nextId = prefs.getInt(KEY_NEXT_ID, 1)
        var cursor = prefs.getInt(KEY_CURSOR, 0)
        var downloaded = 0
        var purgedOld = false

        // Snapshot yesterday's UNPINNED clips for safe swap-purge
        val previousUnpinnedIds = if (purgePreviousAfterSuccess) {
            metaMap.values.filter { !it.pinned }.map { it.id }.toList()
        } else {
            emptyList()
        }

        try {
            // 1. Curated verified 4K ESA/Webb & ESO direct seeds first
            for (seed in DIRECT_SEEDS) {
                if (shouldStop(downloaded, maxClips, mode, deadlineMs)) break
                if (bannedKeys.contains(seed.key) || seenKeys.contains(seed.key) || hasActiveKey(seed.key)) continue
                currentStatusText = "Downloading ${seed.title}..."
                onProgress?.invoke()
                val fn = "cinema_${nextId}.mp4"
                val meta = downloadAndValidateVideo(nextId, seed.key, seed.title, fn, seed.url, seed.allowRotate90)
                if (meta != null) {
                    metaMap[nextId] = meta
                    seenKeys.add(seed.key)
                    nextId++
                    downloaded++
                    if (purgePreviousAfterSuccess && !purgedOld && downloaded >= 3) {
                        purgeIds(previousUnpinnedIds)
                        purgedOld = true
                    }
                    enforceRollingCap()
                    refreshReadyIndex()
                    persistIndex()
                    onProgress?.invoke()
                    sleepInterruptible(cooldownMs)
                } else {
                    seenKeys.add(seed.key)
                }
            }

            // 2. Dynamic NASA Image & Video Library 4K/HD harvester (strictly text-free!)
            var emptyRounds = 0
            var attempts = 0
            val maxAttempts = maxClips * 3
            while (!shouldStop(downloaded, maxClips, mode, deadlineMs) && attempts < maxAttempts) {
                if (totalSizeBytes() >= PRUNE_TARGET_BYTES && (!purgePreviousAfterSuccess || purgedOld)) {
                    break
                }
                val qIdx = cursor % NASA_VIDEO_QUERIES.size
                val page = 1 + (cursor / NASA_VIDEO_QUERIES.size)
                val query = NASA_VIDEO_QUERIES[qIdx]
                val fn = "cinema_${nextId}.mp4"
                currentStatusText = "Syncing clip ${downloaded + 1} (${formatBytes(totalSizeBytes())} / 15.0 GB)..."
                onProgress?.invoke()
                val meta = fetchFromNasaVideoLibrary(nextId, fn, query, page, attempts % 10)
                if (meta != null) {
                    metaMap[nextId] = meta
                    seenKeys.add(meta.key)
                    nextId++
                    downloaded++
                    emptyRounds = 0
                    if (purgePreviousAfterSuccess && !purgedOld && downloaded >= 3) {
                        purgeIds(previousUnpinnedIds)
                        purgedOld = true
                    }
                    enforceRollingCap()
                    refreshReadyIndex()
                    persistIndex()
                    onProgress?.invoke()
                    sleepInterruptible(cooldownMs)
                } else {
                    emptyRounds++
                    // Only recycle seenKeys for future nights (never re-download clips already active on disk!)
                    if (emptyRounds >= NASA_VIDEO_QUERIES.size) {
                        seenKeys.clear()
                        for (m in metaMap.values) seenKeys.add(m.key)
                        break
                    }
                }
                cursor++
                attempts++
            }

            if (downloaded > 0) {
                prefs.edit()
                    .putInt(KEY_NEXT_ID, nextId)
                    .putInt(KEY_CURSOR, cursor)
                    .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
                    .putInt(KEY_LAST_SYNC_COUNT, downloaded)
                    .apply()
            }
        } catch (_: Throwable) {
        } finally {
            enforceRollingCap()
            refreshReadyIndex()
            persistIndex()
        }
    }

    private fun shouldStop(downloaded: Int, maxClips: Int, mode: String, deadlineMs: Long): Boolean {
        if (cancelRequested.get()) return true
        if (System.currentTimeMillis() >= deadlineMs) return true
        if (downloaded >= maxClips) return true
        if (!isOnUnmeteredWifi()) return true
        if (!hasEnoughDeviceSpace()) return true
        if (mode == "overnight") {
            val (charging, _) = batteryState()
            if (!charging) return true
        }
        return false
    }

    private fun purgeIds(ids: List<Int>) {
        for (id in ids) {
            val m = metaMap[id] ?: continue
            if (m.pinned) continue
            metaMap.remove(id)
            val f = videoFile(m)
            if (f.exists()) f.delete()
        }
    }

    private fun sleepInterruptible(ms: Long) {
        var rem = ms
        while (rem > 0 && !cancelRequested.get()) {
            val step = minOf(rem, 250L)
            try { Thread.sleep(step) } catch (_: InterruptedException) { break }
            rem -= step
        }
    }

    private fun isCleanVisualTitle(title: String, desc: String): Boolean {
        val combined = "${title.lowercase(Locale.US)} ${desc.take(260).lowercase(Locale.US)}"
        for (bad in REJECT_WORDS) {
            if (combined.contains(bad)) return false
        }
        return true
    }

    private fun fetchFromNasaVideoLibrary(
        id: Int,
        fileName: String,
        query: String,
        page: Int,
        itemOffset: Int
    ): VideoMeta? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://images-api.nasa.gov/search?q=$encoded&media_type=video&page=$page&page_size=25"
        val body = httpGetString(searchUrl) ?: return null
        val items = JSONObject(body).optJSONObject("collection")?.optJSONArray("items") ?: return null
        val count = items.length()
        if (count == 0) return null

        for (step in 0 until count) {
            if (cancelRequested.get() || !isOnUnmeteredWifi()) return null
            val i = (step + itemOffset) % count
            val item = items.optJSONObject(i) ?: continue
            val dataObj = item.optJSONArray("data")?.optJSONObject(0) ?: continue
            val nasaId = dataObj.optString("nasa_id", "")
            val title = dataObj.optString("title", "NASA Deep Space").trim()
            val desc = dataObj.optString("description", "")
            val key = "nasa_$nasaId"
            if (nasaId.isBlank() || bannedKeys.contains(key) || seenKeys.contains(key) || hasActiveKey(key)) continue
            if (!isCleanVisualTitle(title, desc)) {
                seenKeys.add(key)
                continue
            }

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

            val cleanTitle = if (title.length > 48) title.take(45) + "..." else title
            val meta = downloadAndValidateVideo(id, key, cleanTitle, fileName, chosen, allowRotate90 = true)
            if (meta != null) return meta
            seenKeys.add(key)
        }
        return null
    }

    private fun downloadAndValidateVideo(
        id: Int,
        key: String,
        title: String,
        fileName: String,
        urlStr: String,
        allowRotate90: Boolean
    ): VideoMeta? {
        if (cancelRequested.get() || !isOnUnmeteredWifi()) return null
        val contentLen = headContentLength(urlStr)
        if (contentLen > MAX_CLIP_BYTES || (contentLen in 1 until MIN_CLIP_BYTES)) return null

        val target = File(vaultDir, fileName)
        val tmp = File(vaultDir, "$fileName.tmp")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 35_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "BeatWall/15.1 (Android Live Wallpaper)")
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
                        checkCounter++
                        if (checkCounter >= 8) {
                            checkCounter = 0
                            if (cancelRequested.get() || !isOnUnmeteredWifi()) {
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

            // Mandatory MediaMetadataRetriever codec & decodability check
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
                // Keep pure visual cinema (12s..115s; rejects >2 min narrated press documentaries)
                if (!okFrame || maxOf(w, h) < 720 || minOf(w, h) < 480 || durMs < 12_000L || durMs > 115_000L) {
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
                title = title,
                fileName = fileName,
                width = w,
                height = h,
                durationMs = durMs,
                sizeBytes = target.length(),
                addedMs = System.currentTimeMillis(),
                allowRotate90 = allowRotate90,
                pinned = false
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
                setRequestProperty("User-Agent", "BeatWall/15.1 (Android Live Wallpaper)")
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
                setRequestProperty("User-Agent", "BeatWall/15.1 (Android Live Wallpaper)")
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

    /** Rolling 15.0 GB FIFO eviction of oldest UNPINNED clips once vault exceeds cap. */
    private fun enforceRollingCap() {
        if (totalSizeBytes() <= MAX_VAULT_BYTES) return
        val ordered = metaMap.values.filter { !it.pinned }.sortedBy { it.addedMs }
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

    private fun formatBytes(bytes: Long): String {
        return if (bytes >= 1024L * 1024L * 1024L) {
            String.format(Locale.US, "%.2f GB", bytes / (1024f * 1024f * 1024f))
        } else {
            String.format(Locale.US, "%.0f MB", bytes / (1024f * 1024f))
        }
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
                        title = o.optString("title", "Deep Space Cinema"),
                        fileName = o.getString("file"),
                        width = o.optInt("w", 1920),
                        height = o.optInt("h", 1080),
                        durationMs = o.optLong("dur", 30_000L),
                        sizeBytes = o.optLong("sz", 0L),
                        addedMs = o.optLong("t", 0L),
                        allowRotate90 = o.optBoolean("rot", true),
                        pinned = o.optBoolean("pin", false)
                    )
                    if (videoFile(m).exists()) {
                        metaMap[m.id] = m
                    }
                }
            }
            if (seenFile.exists()) {
                val arr = JSONArray(seenFile.readText())
                for (i in 0 until arr.length()) seenKeys.add(arr.getString(i))
            }
            if (bannedFile.exists()) {
                val arr = JSONArray(bannedFile.readText())
                for (i in 0 until arr.length()) bannedKeys.add(arr.getString(i))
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
                    put("title", m.title)
                    put("file", m.fileName)
                    put("w", m.width)
                    put("h", m.height)
                    put("dur", m.durationMs)
                    put("sz", m.sizeBytes)
                    put("t", m.addedMs)
                    put("rot", m.allowRotate90)
                    put("pin", m.pinned)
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

            val bArr = JSONArray()
            for (k in bannedKeys) bArr.put(k)
            val bTmp = File(vaultDir, "banned_video_keys.json.tmp")
            bTmp.writeText(bArr.toString())
            if (bannedFile.exists()) bannedFile.delete()
            bTmp.renameTo(bannedFile)
        } catch (_: Throwable) {
        }
    }
}
