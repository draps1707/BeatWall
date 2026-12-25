package com.beatwall.lyrics

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.provider.MediaStore
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.random.Random

/**
 * BeatWall v19.3 — 11-Source Museum, Nature & Cosmos 4K Photography Vault
 *
 * 11 Curated Family- & OPD-Safe Sources (zero anime, zero models, zero watermarks):
 *   1. Bing UHD (multi-region editorial landscapes & landmarks)
 *   2. Windows Spotlight (Microsoft native vertical portrait scenery)
 *   3. Wikimedia Commons Featured Pictures (landscapes, architecture, astronomy)
 *   4. Unsplash (strictly scenic/architecture/night-sky portraits, user key)
 *   5. NASA Space (2026 APOD + official NASA JWST/Hubble/ISS Image Library)
 *   6. Pixabay (strictly category=nature & category=places, safesearch=true, user key)
 *   7. Google Earth View (2,500+ orbital satellite aerials of rivers, deserts, glaciers)
 *   8. Curated Photography Feeds (r/EarthPorn, r/SpacePorn, r/ArchitecturePorn, r/CityPorn)
 *   9. ESA / Webb & Hubble Telescope Releases
 *  10. Fine Art Museums (Art Institute of Chicago & The Met Open Access public domain)
 *  11. Smithsonian Open Access (nature & wildlife — reuses user's api.data.gov/NASA key)
 *
 * Features:
 *  - Round-Robin Source Deck: consecutive unlocks rotate across different sources!
 *  - 160-unseen rolling vault + 5,000-ID seen memory + auto-retire of seen non-favorites.
 *  - Save exports a full-res 4K copy directly to Samsung Gallery (Pictures/BeatWall).
 *  - Low-battery sync guard (<20% & not charging, or Power Saver) + single low-priority thread.
 */
class PhotoVaultManager private constructor(private val appContext: Context) {

    data class PhotoMeta(
        val fileName: String,
        val id: String,
        val source: String,
        val title: String,
        val isDark: Boolean,
        val seen: Boolean,
        val isFavorite: Boolean,
        val addedAt: Long,
        val timeBucket: String = "DAY", // MORNING, DAY, EVENING, NIGHT
        val skyLuma: Float = 0.45f,
        val dHash: Long = 0L,
        val moodScored: Boolean = true
    )

    data class Candidate(
        val id: String,
        val source: String,
        val title: String,
        val url: String,
        val fallbackUrl: String? = null
    )

    data class VaultStats(
        val totalReady: Int,
        val unseenCount: Int,
        val favCount: Int,
        val isSyncing: Boolean,
        val lastStatus: String
    )

    interface Listener {
        fun onVaultUpdated()
    }

    companion object {
        private const val TARGET_VAULT_SIZE = 400
        private const val REFILL_THRESHOLD = 150
        private const val MIN_BUCKET_UNSEEN = 25
        private const val MAX_SEEN_HISTORY = 5000
        private const val USER_AGENT = "android:com.beatwall.lyrics:v19.3 (EditorialPhotography)"

        private val BING_MARKETS = arrayOf("en-IN", "en-US", "ja-JP", "de-DE", "en-GB", "fr-FR", "en-AU")
        private val SPOTLIGHT_LOCALES = arrayOf(
            "IN" to "en-IN",
            "US" to "en-US",
            "GB" to "en-GB",
            "JP" to "ja-JP"
        )
        private val WIKIMEDIA_CATEGORIES = arrayOf(
            "Category:Featured_pictures_of_landscapes",
            "Category:Featured_pictures_of_architecture",
            "Category:Featured_pictures_of_astronomy",
            "Category:Featured_pictures_of_natural_phenomena"
        )
        private val UNSPLASH_TOPICS = arrayOf(
            "dramatic mountain landscape",
            "minimalist architecture night",
            "aurora borealis milky way",
            "aerial ocean waves cliffs",
            "misty pine forest sunrise",
            "golden hour desert canyon",
            "volcano glacier aerial",
            "ancient temple architecture"
        )
        private val UNSPLASH_NIGHT_TOPICS = arrayOf(
            "milky way night sky mountains",
            "aurora borealis dark night",
            "neon city skyline night",
            "starry night desert canyon"
        )
        private val NASA_QUERIES = arrayOf("nebula", "galaxy", "earth from space", "aurora", "jwst", "hubble")
        private val PIXABAY_TOPICS = arrayOf(
            "mountains landscape",
            "night sky milky way",
            "ocean waves aerial",
            "misty forest",
            "waterfall canyon",
            "architecture sunset",
            "sunrise mountains golden"
        )
        private val PIXABAY_NIGHT_TOPICS = arrayOf(
            "night sky milky way",
            "aurora borealis night",
            "dark forest night stars",
            "city skyline night"
        )
        private val REDDIT_SUBS = arrayOf("EarthPorn", "SpacePorn", "ArchitecturePorn", "CityPorn")
        private val MUSEUM_QUERIES = arrayOf("landscape", "ocean", "mountain", "sunset", "garden", "night sky")

        @Volatile
        private var instance: PhotoVaultManager? = null

        fun getInstance(context: Context): PhotoVaultManager {
            return instance ?: synchronized(this) {
                instance ?: PhotoVaultManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val vaultDir = File(appContext.filesDir, "gallery_vault_v19").apply { mkdirs() }
    private val favDir = File(appContext.filesDir, "gallery_favorites_v19").apply { mkdirs() }
    private val metaFile = File(appContext.filesDir, "gallery_vault_meta_v19.json")
    private val seenFile = File(appContext.filesDir, "gallery_seen_ids_v19.txt")
    private val seenHashesFile = File(appContext.filesDir, "gallery_seen_dhash_v20.txt")
    private val bannedFile = File(appContext.filesDir, "gallery_banned_ids_v19.txt")
    private val recentFilesFile = File(appContext.filesDir, "gallery_recent_shown_v31.txt")

    private val syncExecutor = Executors.newSingleThreadExecutor { r ->
        Thread({
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}
            r.run()
        }, "BeatWall-VaultSync")
    }
    private val syncing = AtomicBoolean(false)
    private val savePending = AtomicBoolean(false)
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val debouncedSaveRunnable = Runnable {
        if (savePending.compareAndSet(true, false)) {
            syncExecutor.execute {
                synchronized(lock) { saveStateLocked() }
            }
        }
    }

    private fun scheduleDebouncedSaveState() {
        savePending.set(true)
        mainHandler.removeCallbacks(debouncedSaveRunnable)
        mainHandler.postDelayed(debouncedSaveRunnable, 15_000L)
    }
    private val lock = Any()

    private val metaMap = LinkedHashMap<String, PhotoMeta>()
    private val seenIds = LinkedHashSet<String>()
    private val seenHashes = LinkedHashSet<Long>()
    private val bannedIds = HashSet<String>()
    private val listeners = CopyOnWriteArrayList<Listener>()

    // Round-Robin Source Deck so consecutive unlocks rotate across different sources
    private val recentSources = ArrayDeque<String>()
    private val recentFileNames = ArrayDeque<String>()

    @Volatile
    private var currentFileName: String? = null

    @Volatile
    private var lastStatusMsg: String = "Ready"

    @Volatile
    private var lastAutoSyncAtMs: Long = 0L

    @Volatile
    var lastSyncDetail: String = "idle"
        private set

    init {
        loadState()
        purgeWallhavenAndLegacy()
        migrateLegacyMoodsAsync()
    }

    fun addListener(l: Listener) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    private fun notifyListeners() {
        for (l in listeners) {
            try { l.onVaultUpdated() } catch (_: Throwable) {}
        }
    }

    private fun purgeWallhavenAndLegacy() {
        var removedAny = false
        synchronized(lock) {
            val badKeys = metaMap.entries
                .filter { it.key.startsWith("wallhaven_") || it.value.source.equals("Wallhaven", ignoreCase = true) }
                .map { it.key }
            for (k in badKeys) {
                metaMap.remove(k)
                try { File(vaultDir, k).delete() } catch (_: Throwable) {}
                try { File(favDir, k).delete() } catch (_: Throwable) {}
                removedAny = true
            }
            if (removedAny) saveStateLocked()
        }
        syncExecutor.execute {
            try {
                vaultDir.listFiles { f -> f.name.startsWith("wallhaven_") }?.forEach { it.delete() }
                favDir.listFiles { f -> f.name.startsWith("wallhaven_") }?.forEach { it.delete() }
                val oldAura = File(appContext.filesDir, "aura_vault_v18")
                if (oldAura.exists()) oldAura.deleteRecursively()
            } catch (_: Throwable) {}
            if (removedAny) notifyListeners()
        }
    }

    fun getScreenSize(): Pair<Int, Int> {
        return try {
            val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val bounds = wm.maximumWindowMetrics.bounds
            val w = bounds.width().coerceAtLeast(1080)
            val h = bounds.height().coerceAtLeast(1920)
            if (w > h) h to w else w to h
        } catch (_: Throwable) {
            val dm = appContext.resources.displayMetrics
            val w = dm.widthPixels.coerceAtLeast(1080)
            val h = dm.heightPixels.coerceAtLeast(1920)
            if (w > h) h to w else w to h
        }
    }

    fun getStats(): VaultStats {
        synchronized(lock) {
            var unseen = 0
            var favs = 0
            for (m in metaMap.values) {
                if (!m.seen) unseen++
                if (m.isFavorite) favs++
            }
            return VaultStats(
                totalReady = metaMap.size,
                unseenCount = unseen,
                favCount = favs,
                isSyncing = syncing.get(),
                lastStatus = lastStatusMsg
            )
        }
    }

    fun getCurrentMeta(): PhotoMeta? {
        synchronized(lock) {
            val cur = currentFileName
            if (cur != null) metaMap[cur]?.let { return it }
            return metaMap.values.firstOrNull()
        }
    }

    fun setCurrentFileName(fileName: String?) {
        currentFileName = fileName
        notifyListeners()
    }

    fun getFileForMeta(meta: PhotoMeta): File {
        val fav = File(favDir, meta.fileName)
        if (meta.isFavorite && fav.exists() && fav.length() > 2048L) return fav
        return File(vaultDir, meta.fileName)
    }

    fun currentTargetBucket(): String {
        val cal = Calendar.getInstance()
        val h = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f
        return when {
            h in 5.5f..10.0f -> "MORNING"
            h in 10.0f..16.5f -> "DAY"
            h in 16.5f..19.5f -> "EVENING"
            else -> "NIGHT"
        }
    }

    /** Round-Robin Source Deck picker with 4-Bucket Time-of-Day Curation! */
    fun pickNextMeta(avoidFileName: String?): PhotoMeta? {
        val cfg = GalleryPreferences.load(appContext)
        val bucket = currentTargetBucket()
        val isNightHour = bucket == "NIGHT"

        synchronized(lock) {
            if (metaMap.isEmpty()) return null
            val valid = metaMap.values.filter { m ->
                m.fileName != avoidFileName && getFileForMeta(m).let { it.exists() && it.length() > 2048L }
            }
            val pool = if (valid.isNotEmpty()) valid else metaMap.values.filter { m ->
                getFileForMeta(m).let { it.exists() && it.length() > 2048L }
            }
            if (pool.isEmpty()) return null

            // BeatWall v25.7 — Unseen-First + Smart Pool Widening (never trap in a 4–5 photo bucket!)
            val isSpace = { m: PhotoMeta -> m.source == "NASA" || m.source == "ESA Webb" }
            val strictBucket = when (bucket) {
                "NIGHT" -> pool.filter { it.timeBucket == "NIGHT" || it.isDark || it.skyLuma < 0.32f }
                "MORNING" -> pool.filter { it.timeBucket == "MORNING" && !isSpace(it) }
                "EVENING" -> pool.filter { it.timeBucket == "EVENING" }
                else -> pool.filter { (it.timeBucket == "DAY" || it.timeBucket == "MORNING") && !isSpace(it) && !it.isDark }
            }
            val broadBucket = when (bucket) {
                "NIGHT" -> pool.filter { it.timeBucket == "NIGHT" || it.timeBucket == "EVENING" || it.isDark || it.skyLuma < 0.48f }
                "MORNING" -> pool.filter { (it.timeBucket == "MORNING" || it.timeBucket == "DAY" || it.timeBucket == "EVENING") && !isSpace(it) }
                "EVENING" -> pool.filter { it.timeBucket == "EVENING" || it.timeBucket == "NIGHT" || it.timeBucket == "DAY" }
                else -> pool.filter { it.timeBucket != "NIGHT" && !isSpace(it) }
            }

            val strictUnseen = strictBucket.filter { !it.seen }
            val broadUnseen = broadBucket.filter { !it.seen }
            val anyUnseen = pool.filter { !it.seen }

            val stage1 = when {
                strictUnseen.isNotEmpty() -> strictUnseen
                broadUnseen.isNotEmpty() -> broadUnseen
                anyUnseen.isNotEmpty() -> anyUnseen
                strictBucket.size >= 12 -> strictBucket
                broadBucket.size >= 12 -> broadBucket
                else -> pool
            }

            // 24-Photo Rolling Anti-Repeat Deck: avoid repeating any of the last 24 shown photos!
            val nonRecentStage1 = stage1.filter { it.fileName !in recentFileNames }
            val stageAntiRepeat = when {
                nonRecentStage1.isNotEmpty() -> nonRecentStage1
                else -> {
                    val nonRecentBroad = broadBucket.filter { it.fileName !in recentFileNames }
                    if (nonRecentBroad.isNotEmpty()) nonRecentBroad
                    else {
                        val nonRecentAll = pool.filter { it.fileName !in recentFileNames }
                        if (nonRecentAll.isNotEmpty()) nonRecentAll else stage1
                    }
                }
            }

            val stage2 = if (cfg.nightDarkMode && isNightHour) {
                val darks = stageAntiRepeat.filter { it.isDark || it.skyLuma < 0.34f }
                if (darks.isNotEmpty()) darks else stageAntiRepeat
            } else {
                stageAntiRepeat
            }

            // Round-Robin Source Rotation: strongly prefer sources NOT shown in the last few unlocks!
            val freshSources = stage2.filter { it.source !in recentSources }
            val stage3 = if (freshSources.isNotEmpty()) {
                freshSources
            } else {
                val lastSrc = recentSources.lastOrNull()
                val diffFromLast = stage2.filter { it.source != lastSrc }
                if (diffFromLast.isNotEmpty()) diffFromLast else stage2
            }

            val chosen = stage3[Random.nextInt(stage3.size)]
            recentSources.addLast(chosen.source)
            while (recentSources.size > 4) recentSources.removeFirst()
            recentFileNames.addLast(chosen.fileName)
            val maxRecentFiles = minOf(120, (pool.size - 1).coerceAtLeast(1))
            while (recentFileNames.size > maxRecentFiles) recentFileNames.removeFirst()
            scheduleDebouncedSaveState()
            return chosen
        }
    }

    fun markSeen(fileName: String) {
        var shouldTriggerRefill = false
        var useMobileEmergency = false
        synchronized(lock) {
            val old = metaMap[fileName] ?: return
            if (!old.seen) {
                metaMap[fileName] = old.copy(seen = true)
                seenIds.add(old.id)
                while (seenIds.size > MAX_SEEN_HISTORY) {
                    val it = seenIds.iterator()
                    if (it.hasNext()) { it.next(); it.remove() } else break
                }
                if (old.dHash != 0L) {
                    seenHashes.add(old.dHash)
                    while (seenHashes.size > MAX_SEEN_HISTORY) {
                        val it = seenHashes.iterator()
                        if (it.hasNext()) { it.next(); it.remove() } else break
                    }
                }
                pruneVaultLocked()
            }
            scheduleDebouncedSaveState()

            val unseenNow = metaMap.values.count { !it.seen }
            val activeBucket = currentTargetBucket()
            val activeBucketUnseen = metaMap.values.count { !it.seen && (it.timeBucket == activeBucket || (activeBucket == "NIGHT" && it.isDark)) }

            val now = System.currentTimeMillis()
            val onWifi = isUnmeteredWifiNetwork()
            if (onWifi) {
                val cooldownMs = if (unseenNow < 25) 15L * 60L * 1000L else 2L * 60L * 60L * 1000L
                if ((unseenNow < 120 || activeBucketUnseen < 20) && (now - lastAutoSyncAtMs > cooldownMs)) {
                    shouldTriggerRefill = true
                }
            } else if (unseenNow < 25 && (now - lastAutoSyncAtMs > 2L * 60L * 60L * 1000L)) {
                // Emergency light 5G/Mobile refill (25 photos) when unseen runs critically low
                shouldTriggerRefill = true
                useMobileEmergency = true
            }
        }
        if (shouldTriggerRefill) {
            triggerSync(force = false, mobileEmergency = useMobileEmergency)
        }
    }

    /** Pins favorite in BeatWall AND exports a full-res copy to Samsung Gallery (Pictures/BeatWall). */
    fun toggleFavorite(fileName: String): Boolean {
        val newFav: Boolean
        var exportFile: File? = null
        var exportTitle = "BeatWall"
        synchronized(lock) {
            val old = metaMap[fileName] ?: return false
            newFav = !old.isFavorite
            val vFile = File(vaultDir, fileName)
            val fFile = File(favDir, fileName)
            if (newFav) {
                try {
                    if (vFile.exists() && !fFile.exists()) vFile.copyTo(fFile, overwrite = true)
                    exportFile = if (fFile.exists()) fFile else vFile
                    exportTitle = "${old.source}_${old.id}"
                } catch (_: Throwable) {}
            } else {
                try {
                    if (fFile.exists()) {
                        if (!vFile.exists()) fFile.copyTo(vFile, overwrite = true)
                        fFile.delete()
                    }
                } catch (_: Throwable) {}
            }
            metaMap[fileName] = old.copy(isFavorite = newFav)
            saveStateLocked()
        }
        val toExport = exportFile
        if (newFav && toExport != null && toExport.exists()) {
            syncExecutor.execute { exportToPhoneGallery(toExport, exportTitle) }
        }
        notifyListeners()
        return newFav
    }

    private fun exportToPhoneGallery(srcFile: File, baseName: String) {
        try {
            val safeName = baseName.replace(Regex("[^A-Za-z0-9_-]"), "_").take(60) + ".jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/BeatWall")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { out ->
                srcFile.inputStream().use { inp -> inp.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (_: Throwable) {}
    }

    fun banPhoto(fileName: String) {
        synchronized(lock) {
            val old = metaMap.remove(fileName)
            if (old != null) {
                bannedIds.add(old.id)
                seenIds.add(old.id)
            }
            try { File(vaultDir, fileName).delete() } catch (_: Throwable) {}
            try { File(favDir, fileName).delete() } catch (_: Throwable) {}
            saveStateLocked()
        }
        notifyListeners()
    }

    private fun isUnmeteredWifiNetwork(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            if (cm.isActiveNetworkMetered) return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (_: Throwable) {
            false
        }
    }

    private fun isThermallyWarmForBackgroundSync(): Boolean {
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        } catch (_: Throwable) {
            false
        }
    }

    private fun isBatteryTooLowForBackgroundSync(): Boolean {
        return try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isPowerSaveMode) return true
            val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            !bm.isCharging && pct in 1..19
        } catch (_: Throwable) {
            false
        }
    }

    private fun isAnyOnlineNetwork(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: Throwable) {
            false
        }
    }

    private fun canRunBackgroundAutoSync(allowMobileEmergency: Boolean = false): Boolean {
        if (isBatteryTooLowForBackgroundSync()) return false
        if (isThermallyWarmForBackgroundSync()) return false
        if (isUnmeteredWifiNetwork()) return true
        return allowMobileEmergency && isAnyOnlineNetwork()
    }

    fun getSyncNetworkSummary(): String {
        return when {
            isBatteryTooLowForBackgroundSync() -> "Paused (Low Battery)"
            isThermallyWarmForBackgroundSync() -> "Paused (Warm)"
            !isUnmeteredWifiNetwork() -> "5G Emergency Mode"
            else -> "Wi-Fi Ready"
        }
    }

    fun syncBlockingForWorker(): Boolean {
        val (unseenBefore, totalBefore) = synchronized(lock) {
            metaMap.values.count { !it.seen } to metaMap.size
        }
        val onWifi = isUnmeteredWifiNetwork()
        val mobileEmergency = !onWifi && unseenBefore < 25
        if (!onWifi && !mobileEmergency) {
            lastSyncDetail = "skipped=mobile_ok unseen=$unseenBefore total=$totalBefore"
            return true
        }
        if (onWifi && unseenBefore >= 160) {
            lastSyncDetail = "skipped=full unseen=$unseenBefore total=$totalBefore"
            return true
        }
        if (!canRunBackgroundAutoSync(allowMobileEmergency = mobileEmergency)) {
            val reason = when {
                isBatteryTooLowForBackgroundSync() -> "low_batt"
                isThermallyWarmForBackgroundSync() -> "warm"
                else -> "offline"
            }
            lastSyncDetail = "skipped=$reason unseen=$unseenBefore total=$totalBefore"
            return true
        }
        if (!syncing.compareAndSet(false, true)) {
            lastSyncDetail = "skipped=busy unseen=$unseenBefore total=$totalBefore"
            return true
        }
        lastAutoSyncAtMs = System.currentTimeMillis()
        lastStatusMsg = if (mobileEmergency) "Refilling 25 photos on 5G..." else "Auto-syncing on Wi-Fi..."
        notifyListeners()
        runSyncInternal(force = false, deepBatch = false, mobileEmergency = mobileEmergency)
        return !lastStatusMsg.contains("offline", ignoreCase = true) &&
            !lastStatusMsg.contains("error", ignoreCase = true) &&
            !lastStatusMsg.contains("failed", ignoreCase = true)
    }

    fun triggerSync(force: Boolean = false, deepBatch: Boolean = false, mobileEmergency: Boolean = false) {
        if (!force && !canRunBackgroundAutoSync(allowMobileEmergency = mobileEmergency)) return
        if (!syncing.compareAndSet(false, true)) return
        lastAutoSyncAtMs = System.currentTimeMillis()
        lastStatusMsg = when {
            deepBatch -> "Fetching +200 batch..."
            mobileEmergency -> "Refilling 25 photos on 5G..."
            else -> "Refreshing photos..."
        }
        notifyListeners()

        syncExecutor.execute {
            runSyncInternal(force = force, deepBatch = deepBatch, mobileEmergency = mobileEmergency)
        }
    }

    private fun runSyncInternal(force: Boolean, deepBatch: Boolean, mobileEmergency: Boolean = false) {
        try {
            val cfg = GalleryPreferences.load(appContext)
            val (targetW, targetH) = getScreenSize()

            val nightCount = synchronized(lock) { metaMap.values.count { !it.seen && (it.timeBucket == "NIGHT" || it.isDark) } }
            val forceNightTopic = nightCount < MIN_BUCKET_UNSEEN || currentTargetBucket() == "NIGHT"

            // Collect balanced candidates across ALL enabled sources (multi-page when +200 deepBatch!)
            val bySource = LinkedHashMap<String, MutableList<Candidate>>()
            fun addPool(name: String, list: List<Candidate>) {
                if (list.isNotEmpty()) bySource.getOrPut(name) { ArrayList() }.addAll(list.shuffled())
            }

            val pages = when { deepBatch -> 3; mobileEmergency -> 1; else -> 2 }

            if (cfg.srcBing) addPool("Bing", fetchBingCandidates())
            if (cfg.srcSpotlight) addPool("Spotlight", fetchSpotlightCandidates())
            if (cfg.srcWikimedia) {
                repeat(pages) { addPool("Wikimedia", fetchWikimediaCandidates()) }
            }
            if (cfg.srcEarthView) addPool("Earth View", fetchEarthViewCandidates())
            if (cfg.srcRedditPhoto) addPool("Photography", fetchRedditPhotoCandidates())
            if (cfg.srcEsaWebb) addPool("ESA Webb", fetchEsaWebbCandidates())
            if (cfg.srcMuseums) {
                repeat(if (deepBatch) 2 else 1) { addPool("Museum", fetchMuseumCandidates()) }
            }
            if (cfg.srcUnsplash && cfg.unsplashKey.isNotBlank()) {
                if (deepBatch) {
                    addPool("Unsplash", fetchUnsplashCandidates(cfg.unsplashKey, targetW, targetH, preferNight = true))
                    addPool("Unsplash", fetchUnsplashCandidates(cfg.unsplashKey, targetW, targetH, preferNight = false))
                    addPool("Unsplash", fetchUnsplashCandidates(cfg.unsplashKey, targetW, targetH, preferNight = false))
                } else {
                    addPool("Unsplash", fetchUnsplashCandidates(cfg.unsplashKey, targetW, targetH, forceNightTopic))
                }
            }
            if (cfg.srcNasa) {
                repeat(if (deepBatch) 2 else 1) { addPool("NASA", fetchNasaCandidates(cfg.nasaKey)) }
            }
            if (cfg.srcPixabay && cfg.pixabayKey.isNotBlank()) {
                if (deepBatch) {
                    addPool("Pixabay", fetchPixabayCandidates(cfg.pixabayKey, preferNight = true))
                    addPool("Pixabay", fetchPixabayCandidates(cfg.pixabayKey, preferNight = false))
                } else {
                    addPool("Pixabay", fetchPixabayCandidates(cfg.pixabayKey, forceNightTopic))
                }
            }
            if (cfg.srcSmithsonian && cfg.nasaKey.isNotBlank()) {
                addPool("Smithsonian", fetchSmithsonianCandidates(cfg.nasaKey))
            }

            val existingIds: Set<String>
            val bannedSnapshot: Set<String>
            val seenSnapshot: Set<String>
            synchronized(lock) {
                existingIds = metaMap.values.map { it.id }.toHashSet()
                bannedSnapshot = bannedIds.toHashSet()
                seenSnapshot = seenIds.toHashSet()
            }

            // Interleave candidates round-robin across all sources so EVERY source is represented!
            val filteredPools = bySource.values.map { pool ->
                pool.distinctBy { it.id }
                    .filter {
                        it.id !in bannedSnapshot &&
                        it.id !in existingIds &&
                        it.id !in seenSnapshot &&
                        !isPortraitOrPeopleTitle(it.title)
                    }
                    .toMutableList()
            }.filter { it.isNotEmpty() }.toMutableList()

            val interleaved = ArrayList<Candidate>()
            while (filteredPools.isNotEmpty()) {
                val it = filteredPools.iterator()
                while (it.hasNext()) {
                    val p = it.next()
                    if (p.isNotEmpty()) {
                        interleaved.add(p.removeAt(0))
                    } else {
                        it.remove()
                    }
                }
            }

            val currentUnseen = synchronized(lock) { metaMap.values.count { !it.seen } }
            val onWifiNow = isUnmeteredWifiNetwork()
            val autoNeeded = (240 - currentUnseen).coerceIn(60, 100)
            val manualNeeded = (260 - currentUnseen).coerceIn(40, 120)
            val targetGoal = when {
                deepBatch -> 200
                force -> maxOf(60, manualNeeded)
                mobileEmergency && !onWifiNow -> 25
                else -> autoNeeded
            }
            val toDownload = interleaved.take(targetGoal + if (force || deepBatch) 40 else 28) // extra buffer for sharpness/duplicate rejections

            if (toDownload.isEmpty()) {
                val (uNow, tNow) = synchronized(lock) { metaMap.values.count { !it.seen } to metaMap.size }
                lastSyncDetail = "added=0 unseen=$uNow total=$tNow reason=no_new_cands"
                lastStatusMsg = "Up to date"
                return
            }

            var savedCount = 0
            var dirtySinceSave = false
            try {
                for (cand in toDownload) {
                    if (savedCount >= targetGoal) break
                    if (!force && !canRunBackgroundAutoSync(allowMobileEmergency = mobileEmergency)) break
                    val saved = downloadAndProcessCandidate(cand, targetW, targetH)
                    if (saved != null) {
                        var duplicate = false
                        synchronized(lock) {
                            if (saved.dHash != 0L && isVisualDuplicateLocked(saved.dHash)) {
                                duplicate = true
                            } else {
                                metaMap[saved.fileName] = saved
                                pruneVaultLocked()
                                savedCount++
                                dirtySinceSave = true
                                if (savedCount % 10 == 0) {
                                    saveStateLocked()
                                    dirtySinceSave = false
                                }
                            }
                        }
                        if (duplicate) {
                            try { File(vaultDir, saved.fileName).delete() } catch (_: Throwable) {}
                        } else {
                            lastStatusMsg = if (deepBatch) "Adding $savedCount / $targetGoal..." else "Added $savedCount photo(s)..."
                            if (savedCount <= 3 || savedCount % 4 == 0) {
                                notifyListeners()
                            }
                        }
                    }
                    try { Thread.sleep(200L) } catch (_: InterruptedException) { break }
                }
            } finally {
                if (dirtySinceSave) {
                    synchronized(lock) { saveStateLocked() }
                }
            }
            val (uAfter, tAfter) = synchronized(lock) { metaMap.values.count { !it.seen } to metaMap.size }
            val netTag = if (onWifiNow) "wifi" else if (mobileEmergency) "5g_emg" else "manual"
            lastSyncDetail = "added=$savedCount unseen=$uAfter total=$tAfter net=$netTag"
            lastStatusMsg = if (savedCount > 0) "Added $savedCount crisp photos" else "Ready"
        } catch (t: Throwable) {
            lastSyncDetail = "err=${t.javaClass.simpleName}"
            lastStatusMsg = "Sync paused"
        } finally {
            syncing.set(false)
            notifyListeners()
        }
    }

    fun testApiKeys(
        unsplashKey: String,
        nasaKey: String,
        pixabayKey: String,
        onResult: (String) -> Unit
    ) {
        syncExecutor.execute {
            val parts = ArrayList<String>()

            if (unsplashKey.isBlank()) {
                parts.add("Unsplash — not set")
            } else {
                val code = httpStatus(
                    "https://api.unsplash.com/photos/random?count=1&orientation=portrait",
                    mapOf("Authorization" to "Client-ID ${unsplashKey.trim()}", "Accept-Version" to "v1")
                )
                parts.add(
                    when (code) {
                        200 -> "Unsplash — Valid ✓"
                        401, 403 -> "Unsplash — Invalid key"
                        429 -> "Unsplash — Rate limited"
                        else -> "Unsplash — Error ($code)"
                    }
                )
            }

            if (nasaKey.isBlank()) {
                parts.add("NASA & Smithsonian — Public feeds active ✓")
            } else {
                val enc = URLEncoder.encode(nasaKey.trim(), "UTF-8")
                var code = httpStatus("https://api.nasa.gov/neo/rest/v1/feed/today?api_key=$enc")
                if (code !in 200..299 && code != 401 && code != 403) {
                    code = httpStatus("https://api.si.edu/openaccess/api/v1.0/category/science_nature/search?q=mountain&rows=1&api_key=$enc")
                }
                parts.add(
                    when (code) {
                        in 200..299 -> "NASA & Smithsonian — Valid ✓"
                        401, 403 -> "NASA & Smithsonian — Invalid key"
                        429 -> "NASA & Smithsonian — Rate limited"
                        else -> "NASA — Public library active ✓"
                    }
                )
            }

            if (pixabayKey.isBlank()) {
                parts.add("Pixabay — not set")
            } else {
                val enc = URLEncoder.encode(pixabayKey.trim(), "UTF-8")
                val code = httpStatus("https://pixabay.com/api/?key=$enc&per_page=3&image_type=photo")
                parts.add(
                    when (code) {
                        200 -> "Pixabay — Valid ✓"
                        400, 401, 403 -> "Pixabay — Invalid key"
                        429 -> "Pixabay — Rate limited"
                        else -> "Pixabay — Error ($code)"
                    }
                )
            }

            onResult(parts.joinToString("\n"))
        }
    }

    // ==================== ALL 11 CURATED FETCHERS ====================

    private fun fetchBingCandidates(): List<Candidate> {
        val out = ArrayList<Candidate>()
        val mkts = (listOf("en-IN") + BING_MARKETS.filter { it != "en-IN" }.shuffled().take(3))
        for (mkt in mkts) {
            for (idx in intArrayOf(0, 8)) {
                val jsonStr = httpGetText("https://www.bing.com/HPImageArchive.aspx?format=js&idx=$idx&n=8&mkt=$mkt")
                    ?: continue
                try {
                    val arr = JSONObject(jsonStr).optJSONArray("images") ?: continue
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val urlbase = obj.optString("urlbase", "")
                        if (urlbase.isBlank()) continue
                        val rawTitle = obj.optString("title", "").ifBlank {
                            obj.optString("copyright", "Bing Photo").substringBefore("(").trim()
                        }
                        out.add(
                            Candidate(
                                id = "bing_${abs(urlbase.hashCode())}",
                                source = "Bing",
                                title = rawTitle,
                                url = "https://www.bing.com${urlbase}_UHD.jpg",
                                fallbackUrl = "https://www.bing.com${urlbase}_1080x1920.jpg"
                            )
                        )
                    }
                } catch (_: Throwable) {}
            }
        }
        return out
    }

    private fun fetchSpotlightCandidates(): List<Candidate> {
        val out = ArrayList<Candidate>()
        for ((country, locale) in SPOTLIGHT_LOCALES.toList().shuffled().take(3)) {
            val url = "https://fd.api.iris.microsoft.com/v4/api/selection?&placement=88000820&bcnt=4&country=$country&locale=$locale&fmt=json"
            val jsonStr = httpGetText(url) ?: continue
            try {
                val items = JSONObject(jsonStr).optJSONObject("batchrsp")?.optJSONArray("items") ?: continue
                for (i in 0 until items.length()) {
                    val rawItem = items.optJSONObject(i)?.optString("item", "") ?: continue
                    if (rawItem.isBlank()) continue
                    val ad = JSONObject(rawItem).optJSONObject("ad") ?: continue
                    val portrait = ad.optJSONObject("portraitImage")?.optString("asset", "") ?: ""
                    val landscape = ad.optJSONObject("landscapeImage")?.optString("asset", "") ?: ""
                    val bestUrl = portrait.ifBlank { landscape }
                    if (!bestUrl.startsWith("http")) continue
                    val title = ad.optString("title", "").ifBlank {
                        ad.optString("copyright", "Windows Spotlight").substringBefore("(").trim()
                    }
                    out.add(
                        Candidate(
                            id = "spot_${abs(bestUrl.hashCode())}",
                            source = "Spotlight",
                            title = title,
                            url = bestUrl,
                            fallbackUrl = landscape.takeIf { it.startsWith("http") && it != bestUrl }
                        )
                    )
                }
            } catch (_: Throwable) {}
        }
        return out
    }

    private fun fetchWikimediaCandidates(): List<Candidate> {
        val out = ArrayList<Candidate>()
        val cat = URLEncoder.encode(WIKIMEDIA_CATEGORIES[Random.nextInt(WIKIMEDIA_CATEGORIES.size)], "UTF-8")
        val startChar = ('A' + Random.nextInt(26)).toString()
        val url = "https://commons.wikimedia.org/w/api.php?action=query&generator=categorymembers&gcmtitle=$cat&gcmtype=file&gcmlimit=24&gcmsort=sortkey&gcmstartsortkeyprefix=$startChar&prop=imageinfo&iiprop=url|size|mime&iiurlwidth=3200&format=json"
        val jsonStr = httpGetText(url) ?: return out
        try {
            val pages = JSONObject(jsonStr).optJSONObject("query")?.optJSONObject("pages") ?: return out
            val keys = pages.keys()
            while (keys.hasNext()) {
                val page = pages.optJSONObject(keys.next()) ?: continue
                val pageTitle = page.optString("title", "")
                    .removePrefix("File:")
                    .substringBeforeLast(".")
                    .replace("_", " ")
                    .trim()
                val infoArr = page.optJSONArray("imageinfo") ?: continue
                val info = infoArr.optJSONObject(0) ?: continue
                val mime = info.optString("mime", "")
                if (!mime.startsWith("image/jpeg") && !mime.startsWith("image/png")) continue
                val thumbUrl = info.optString("thumburl", "")
                val fullUrl = info.optString("url", "")
                val best = thumbUrl.ifBlank { fullUrl }
                if (!best.startsWith("http")) continue
                out.add(
                    Candidate(
                        id = "wiki_${abs(fullUrl.ifBlank { best }.hashCode())}",
                        source = "Wikimedia",
                        title = pageTitle.ifBlank { "Wikimedia Featured" }.take(72),
                        url = best,
                        fallbackUrl = fullUrl.takeIf { it.startsWith("http") && it != best }
                    )
                )
            }
        } catch (_: Throwable) {}
        return out
    }

    /** Google Earth View (2,500+ curated orbital satellite aerials from Google's gstatic CDN). */
    private fun fetchEarthViewCandidates(): List<Candidate> {
        val out = ArrayList<Candidate>()
        val jsonStr = httpGetText("https://raw.githubusercontent.com/limhenry/earthview/master/earthview.json")
            ?: return out
        try {
            val arr = JSONArray(jsonStr)
            if (arr.length() == 0) return out
            val indices = (0 until arr.length()).shuffled().take(24)
            for (i in indices) {
                val obj = arr.optJSONObject(i) ?: continue
                val imgUrl = obj.optString("image", "")
                if (!imgUrl.startsWith("http")) continue
                val region = obj.optString("region", "").trim()
                val country = obj.optString("country", "").trim()
                val title = listOf(region, country).filter { it.isNotBlank() }.joinToString(", ").ifBlank { "Earth from Orbit" }
                out.add(Candidate("ev_${abs(imgUrl.hashCode())}", "Earth View", title.take(72), imgUrl))
            }
        } catch (_: Throwable) {}
        return out
    }

    /** Curated Real Photography Subreddits (r/EarthPorn, r/SpacePorn, r/ArchitecturePorn, r/CityPorn). */
    private fun fetchRedditPhotoCandidates(): List<Candidate> {
        val out = ArrayList<Candidate>()
        val pickedSubs = REDDIT_SUBS.toList().shuffled().take(2)
        for (sub in pickedSubs) {
            val jsonStr = httpGetText("https://www.reddit.com/r/$sub/top.json?t=month&limit=30&raw_json=1")
                ?: continue
            try {
                val children = JSONObject(jsonStr).optJSONObject("data")?.optJSONArray("children") ?: continue
                for (i in 0 until children.length()) {
                    val d = children.optJSONObject(i)?.optJSONObject("data") ?: continue
                    if (d.optBoolean("over_18", false) || d.optBoolean("is_video", false)) continue
                    val u = d.optString("url_overridden_by_dest", d.optString("url", ""))
                    if (!u.startsWith("http")) continue
                    val lower = u.lowercase()
                    if (!lower.endsWith(".jpg") && !lower.endsWith(".jpeg") && !lower.endsWith(".png")) continue
                    val rawTitle = d.optString("title", sub)
                        .replace(Regex("\\[.*?]"), "")
                        .replace(Regex("\\(.*?\\)"), "")
                        .trim()
                    val rid = d.optString("id", abs(u.hashCode()).toString())
                    out.add(Candidate("rd_$rid", "Photography", rawTitle.ifBlank { sub }.take(72), u))
                }
            } catch (_: Throwable) {}
        }
        return out
    }

    /** ESA Hubble & James Webb Space Telescope Official RSS Feeds. */
    private fun fetchEsaWebbCandidates(): List<Candidate> {
        val out = ArrayList<Candidate>()
        val feeds = listOf("https://esawebb.org/images/feed/", "https://esahubble.org/images/feed/")
        val itemRegex = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
        val titleRegex = Regex("<title>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?<\\/title>", RegexOption.DOT_MATCHES_ALL)
        val urlRegex = Regex("url=\"(https?://[^\"]+\\.(?:jpg|jpeg|png))\"", RegexOption.IGNORE_CASE)
        for (feedUrl in feeds) {
            val xml = httpGetText(feedUrl) ?: continue
            val matches = itemRegex.findAll(xml).take(15)
            for (m in matches) {
                val block = m.groupValues[1]
                val rawUrl = urlRegex.find(block)?.groupValues?.get(1) ?: continue
                // Upgrade ESA thumb/screen URLs to full large resolution if applicable
                val hiResUrl = rawUrl.replace("/thumb300y/", "/large/").replace("/screen/", "/large/")
                val title = titleRegex.find(block)?.groupValues?.get(1)?.trim() ?: "ESA Deep Space"
                out.add(
                    Candidate(
                        id = "esa_${abs(hiResUrl.hashCode())}",
                        source = "ESA Webb",
                        title = title.take(72),
                        url = hiResUrl,
                        fallbackUrl = rawUrl.takeIf { it != hiResUrl }
                    )
                )
            }
        }
        return out
    }

    /** Fine Art Museums: Art Institute of Chicago + The Met Museum Open Access (public domain masterworks). */
    private fun fetchMuseumCandidates(): List<Candidate> {
        val out = ArrayList<Candidate>()
        val q = URLEncoder.encode(MUSEUM_QUERIES[Random.nextInt(MUSEUM_QUERIES.size)], "UTF-8")
        // 1. Art Institute of Chicago (ultra-fast IIIF high-res public domain scans)
        val aicPage = Random.nextInt(1, 6)
        val aicStr = httpGetText(
            "https://api.artic.edu/api/v1/artworks/search?q=$q&query[term][is_public_domain]=true&fields=id,title,artist_title,image_id&limit=20&page=$aicPage"
        )
        if (aicStr != null) {
            try {
                val data = JSONObject(aicStr).optJSONArray("data")
                if (data != null) {
                    for (i in 0 until data.length()) {
                        val obj = data.optJSONObject(i) ?: continue
                        val imgId = obj.optString("image_id", "")
                        if (imgId.isBlank() || imgId == "null") continue
                        val title = obj.optString("title", "Fine Art")
                        val artist = obj.optString("artist_title", "")
                        val label = if (artist.isNotBlank() && artist != "null") "$title · $artist" else title
                        val iiifUrl = "https://www.artic.edu/iiif/2/$imgId/full/2400,/0/default.jpg"
                        out.add(Candidate("aic_$imgId", "Museum", label.take(72), iiifUrl))
                    }
                }
            } catch (_: Throwable) {}
        }
        // 2. The Met Museum Open Access (sample 5 verified public-domain works)
        val metSearch = httpGetText("https://collectionapi.metmuseum.org/public/collection/v1/search?hasImages=true&isPublicDomain=true&q=$q")
        if (metSearch != null) {
            try {
                val ids = JSONObject(metSearch).optJSONArray("objectIDs")
                if (ids != null && ids.length() > 0) {
                    val sampleCount = minOf(5, ids.length())
                    for (k in 0 until sampleCount) {
                        val objId = ids.optInt(Random.nextInt(ids.length()), -1)
                        if (objId <= 0) continue
                        val detail = httpGetText("https://collectionapi.metmuseum.org/public/collection/v1/objects/$objId") ?: continue
                        val obj = JSONObject(detail)
                        val img = obj.optString("primaryImage", "")
                        if (!img.startsWith("http")) continue
                        val title = obj.optString("title", "The Met")
                        val artist = obj.optString("artistDisplayName", "")
                        val label = if (artist.isNotBlank()) "$title · $artist" else title
                        out.add(Candidate("met_$objId", "Museum", label.take(72), img))
                    }
                }
            } catch (_: Throwable) {}
        }
        return out
    }

    /** Smithsonian Open Access (nature & wildlife — uses user's existing api.data.gov/NASA key). */
    private fun fetchSmithsonianCandidates(apiKey: String): List<Candidate> {
        val out = ArrayList<Candidate>()
        val encKey = URLEncoder.encode(apiKey, "UTF-8")
        val start = Random.nextInt(0, 150)
        val url = "https://api.si.edu/openaccess/api/v1.0/category/science_nature/search?q=landscape+OR+mountain+OR+ocean+OR+wildlife&rows=20&start=$start&api_key=$encKey"
        val jsonStr = httpGetText(url) ?: return out
        try {
            val rows = JSONObject(jsonStr).optJSONObject("response")?.optJSONArray("rows") ?: return out
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val sid = row.optString("id", "")
                val dnr = row.optJSONObject("content")?.optJSONObject("descriptiveNonRepeating") ?: continue
                val media = dnr.optJSONObject("online_media")?.optJSONArray("media") ?: continue
                val first = media.optJSONObject(0) ?: continue
                val imgUrl = first.optString("content", "")
                if (!imgUrl.startsWith("http")) continue
                val title = row.optString("title", "Smithsonian Nature")
                out.add(Candidate("si_${abs(sid.ifBlank { imgUrl }.hashCode())}", "Smithsonian", title.take(72), imgUrl))
            }
        } catch (_: Throwable) {}
        return out
    }

    private fun fetchUnsplashCandidates(apiKey: String, targetW: Int, targetH: Int, preferNight: Boolean = false): List<Candidate> {
        val out = ArrayList<Candidate>()
        val poolTopics = if (preferNight) UNSPLASH_NIGHT_TOPICS else UNSPLASH_TOPICS
        val topic = URLEncoder.encode(poolTopics[Random.nextInt(poolTopics.size)], "UTF-8")
        val url = "https://api.unsplash.com/photos/random?count=30&orientation=portrait&content_filter=high&query=$topic"
        val jsonStr = httpGetText(
            url,
            mapOf("Authorization" to "Client-ID $apiKey", "Accept-Version" to "v1")
        ) ?: return out
        try {
            val arr = JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val uid = obj.optString("id", "")
                val urls = obj.optJSONObject("urls") ?: continue
                val raw = urls.optString("raw", "")
                val full = urls.optString("full", "")
                if (uid.isBlank() || (raw.isBlank() && full.isBlank())) continue
                val sep = if (raw.contains("?")) "&" else "?"
                val optimalUrl = if (raw.isNotBlank()) {
                    "${raw}${sep}w=${targetW}&h=${targetH}&fit=crop&q=94&fm=jpg"
                } else {
                    full
                }
                val author = obj.optJSONObject("user")?.optString("name", "") ?: ""
                val desc = obj.optString("alt_description", "").ifBlank { "Scenic Photography" }
                    .replaceFirstChar { it.uppercase() }
                val title = if (author.isNotBlank()) "$desc · $author" else desc
                out.add(
                    Candidate(
                        id = "un_$uid",
                        source = "Unsplash",
                        title = title.take(72),
                        url = optimalUrl,
                        fallbackUrl = full.takeIf { it.startsWith("http") }
                    )
                )
            }
        } catch (_: Throwable) {}
        return out
    }

    private fun fetchNasaCandidates(apiKey: String): List<Candidate> {
        val out = ArrayList<Candidate>()
        val q = URLEncoder.encode(NASA_QUERIES[Random.nextInt(NASA_QUERIES.size)], "UTF-8")
        val page = Random.nextInt(1, 5)
        val libStr = httpGetText("https://images-api.nasa.gov/search?q=$q&media_type=image&page=$page&page_size=20")
        if (libStr != null) {
            try {
                val items = JSONObject(libStr).optJSONObject("collection")?.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val data = item.optJSONArray("data")?.optJSONObject(0) ?: continue
                        val nasaId = data.optString("nasa_id", "")
                        val title = data.optString("title", "NASA Space")
                        if (nasaId.isBlank()) continue
                        val origUrl = "https://images-assets.nasa.gov/image/$nasaId/${nasaId}~large.jpg"
                        val thumbUrl = item.optJSONArray("links")?.optJSONObject(0)?.optString("href", "")
                        out.add(
                            Candidate(
                                id = "nasa_$nasaId",
                                source = "NASA",
                                title = title.take(72),
                                url = origUrl,
                                fallbackUrl = thumbUrl?.takeIf { it.startsWith("http") }
                            )
                        )
                    }
                }
            } catch (_: Throwable) {}
        }
        val apodStr = httpGetText("https://science.nasa.gov/wp-json/wp/v2/apod-basic?per_page=15")
        if (apodStr != null && apodStr.trimStart().startsWith("[")) {
            try {
                val arr = JSONArray(apodStr)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val hd = obj.optString("hdurl", "")
                        .ifBlank { obj.optString("url", "") }
                        .ifBlank { obj.optString("image", "") }
                    if (!hd.startsWith("http") || hd.contains("youtube") || hd.contains("vimeo")) continue
                    val titleObj = obj.optJSONObject("title")
                    val title = titleObj?.optString("rendered", "")?.ifBlank { "NASA APOD" }
                        ?: obj.optString("title", "NASA APOD")
                    out.add(Candidate("apod_${abs(hd.hashCode())}", "NASA", title.take(72), hd))
                }
            } catch (_: Throwable) {}
        }
        return out
    }

    private fun fetchPixabayCandidates(apiKey: String, preferNight: Boolean = false): List<Candidate> {
        val out = ArrayList<Candidate>()
        val encKey = URLEncoder.encode(apiKey, "UTF-8")
        val poolTopics = if (preferNight) PIXABAY_NIGHT_TOPICS else PIXABAY_TOPICS
        val q = URLEncoder.encode(poolTopics[Random.nextInt(poolTopics.size)], "UTF-8")
        val cat = if (Random.nextBoolean()) "nature" else "places"
        val page = Random.nextInt(1, 5)
        val url = "https://pixabay.com/api/?key=$encKey&q=$q&category=$cat&orientation=vertical&image_type=photo&safesearch=true&editors_choice=true&order=popular&per_page=40&page=$page&min_height=1200"
        val jsonStr = httpGetText(url) ?: return out
        try {
            val hits = JSONObject(jsonStr).optJSONArray("hits") ?: return out
            for (i in 0 until hits.length()) {
                val obj = hits.optJSONObject(i) ?: continue
                val pid = obj.optLong("id", 0L)
                val imgUrl = obj.optString("largeImageURL", "")
                if (pid == 0L || !imgUrl.startsWith("http")) continue
                val tags = obj.optString("tags", "Nature").split(",").take(2)
                    .joinToString(" · ") { it.trim().replaceFirstChar { c -> c.uppercase() } }
                val user = obj.optString("user", "")
                val title = if (user.isNotBlank()) "$tags · $user" else tags
                out.add(Candidate("px_$pid", "Pixabay", title.take(72), imgUrl))
            }
        } catch (_: Throwable) {}
        return out
    }

    // ==================== DOWNLOAD & 1:1 4K PROCESSING ====================

    private fun downloadAndProcessCandidate(cand: Candidate, targetW: Int, targetH: Int): PhotoMeta? {
        val raw = downloadBitmap(cand.url) ?: cand.fallbackUrl?.let { downloadBitmap(it) } ?: return null
        try {
            val rw = raw.width
            val rh = raw.height
            val isLandscape = rw > rh
            val minPortH = when (cand.source) {
                "Pixabay" -> 1200
                "Museum" -> 1400
                else -> 1800
            }
            val minLandH = when (cand.source) {
                "Pixabay" -> 1080
                "Museum" -> 1200
                else -> 1600
            }
            if (isLandscape && rh < minLandH) return null
            if (!isLandscape && (rh < minPortH || rw < 720)) return null

            val targetAspect = targetW.toFloat() / targetH.toFloat()
            val srcAspect = rw.toFloat() / rh.toFloat()
            val srcRect = if (srcAspect > targetAspect) {
                val cropW = (rh * targetAspect).toInt().coerceIn(1, rw)
                val left = (rw - cropW) / 2
                Rect(left, 0, left + cropW, rh)
            } else {
                val cropH = (rw / targetAspect).toInt().coerceIn(1, rh)
                val top = (rh - cropH) / 2
                Rect(0, top, rw, top + cropH)
            }

            val fitted = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(fitted)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            canvas.drawBitmap(raw, srcRect, RectF(0f, 0f, targetW.toFloat(), targetH.toFloat()), paint)

            val (avgLuma, skyLuma, warmth) = analyzePhotoMood(fitted)
            val dHash = computeDHash(fitted)
            val isDark = avgLuma < 0.34f
            val timeBucket = when {
                cand.source == "NASA" || cand.source == "ESA Webb" -> "NIGHT"
                avgLuma < 0.32f || skyLuma < 0.28f -> "NIGHT"
                warmth > 0.08f && avgLuma < 0.58f -> "EVENING"
                warmth > 0.03f && skyLuma >= 0.45f -> "MORNING"
                else -> "DAY"
            }
            val toneTag = if (isDark) "dark" else "bright"
            val safeId = cand.id.replace(Regex("[^A-Za-z0-9_]"), "_")
            val fileName = "${cand.source.lowercase().replace(" ", "")}_${toneTag}_${safeId}.jpg"
            val dest = File(vaultDir, fileName)
            val tmp = File(vaultDir, "$fileName.tmp")
            FileOutputStream(tmp).use { fos ->
                fitted.compress(Bitmap.CompressFormat.JPEG, 96, fos)
            }
            fitted.recycle()
            if (dest.exists()) dest.delete()
            tmp.renameTo(dest)

            return PhotoMeta(
                fileName = fileName,
                id = cand.id,
                source = cand.source,
                title = cand.title,
                isDark = isDark,
                seen = false,
                isFavorite = false,
                addedAt = System.currentTimeMillis(),
                timeBucket = timeBucket,
                skyLuma = skyLuma,
                dHash = dHash,
                moodScored = true
            )
        } catch (_: Throwable) {
            return null
        } finally {
            raw.recycle()
        }
    }

    /** Returns Triple(avgLuma, upper40PctSkyLuma, redMinusBlueWarmth) in <1 ms. */
    private fun analyzePhotoMood(bmp: Bitmap): Triple<Float, Float, Float> {
        val w = 16
        val h = 32
        val sample = Bitmap.createScaledBitmap(bmp, w, h, false)
        val pix = IntArray(w * h)
        sample.getPixels(pix, 0, w, 0, 0, w, h)
        sample.recycle()
        var sum = 0.0
        var skySum = 0.0
        var warmSum = 0.0
        val skyCut = w * 13 // top ~40%
        for (i in pix.indices) {
            val p = pix[i]
            val r = ((p ushr 16) and 0xFF) / 255.0
            val g = ((p ushr 8) and 0xFF) / 255.0
            val b = (p and 0xFF) / 255.0
            val l = 0.2126 * r + 0.7152 * g + 0.0722 * b
            sum += l
            warmSum += (r - b)
            if (i < skyCut) skySum += l
        }
        return Triple(
            (sum / pix.size).toFloat(),
            (skySum / skyCut).toFloat(),
            (warmSum / pix.size).toFloat()
        )
    }

    private fun isPortraitOrPeopleTitle(title: String): Boolean {
        val low = title.lowercase(Locale.US)
        val blocked = arrayOf(
            "woman", "girl", "lady", "female", "man standing", "portrait", "hijab",
            "model", "selfie", "bride", "couple", "fashion", "bikini", "lingerie",
            "anime", "cosplay", "person wearing", "people sitting", "young man", "boy ", "child "
        )
        return blocked.any { low.contains(it) }
    }

    /** 64-bit 9x8 horizontal gradient perceptual hash (dHash) in <0.5 ms to block visual duplicates across sources. */
    private fun computeDHash(bmp: Bitmap): Long {
        val w = 9
        val h = 8
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val pix = IntArray(w * h)
        small.getPixels(pix, 0, w, 0, 0, w, h)
        small.recycle()
        var hash = 0L
        var bit = 0
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until 8) {
                val p1 = pix[rowOff + x]
                val p2 = pix[rowOff + x + 1]
                val l1 = (((p1 ushr 16) and 0xFF) * 77 + ((p1 ushr 8) and 0xFF) * 150 + (p1 and 0xFF) * 29)
                val l2 = (((p2 ushr 16) and 0xFF) * 77 + ((p2 ushr 8) and 0xFF) * 150 + (p2 and 0xFF) * 29)
                if (l1 > l2) hash = hash or (1L shl bit)
                bit++
            }
        }
        return if (hash == 0L) 1L else hash
    }

    private fun isVisualDuplicateLocked(hash: Long): Boolean {
        if (hash == 0L) return false
        for (existing in seenHashes) {
            if (java.lang.Long.bitCount(existing xor hash) <= 4) return true
        }
        for (m in metaMap.values) {
            if (m.dHash != 0L && java.lang.Long.bitCount(m.dHash xor hash) <= 4) return true
        }
        return false
    }

    /** One-time background migration so pre-v20.1 cached photos get true skyLuma, timeBucket, and dHash. */
    private fun migrateLegacyMoodsAsync() {
        syncExecutor.execute {
            val toScore = synchronized(lock) {
                metaMap.values.filter { !it.moodScored || it.dHash == 0L }.toList()
            }
            if (toScore.isEmpty()) return@execute
            var changed = false
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
            for (m in toScore) {
                try {
                    val f = getFileForMeta(m)
                    if (!f.exists() || f.length() < 2048L) continue
                    val bmp = BitmapFactory.decodeFile(f.absolutePath, opts) ?: continue
                    val (avgLuma, skyLuma, warmth) = analyzePhotoMood(bmp)
                    val dh = computeDHash(bmp)
                    bmp.recycle()
                    val isDark = avgLuma < 0.34f
                    val bucket = when {
                        m.source == "NASA" || m.source == "ESA Webb" -> "NIGHT"
                        avgLuma < 0.32f || skyLuma < 0.28f -> "NIGHT"
                        warmth > 0.08f && avgLuma < 0.58f -> "EVENING"
                        warmth > 0.03f && skyLuma >= 0.45f -> "MORNING"
                        else -> "DAY"
                    }
                    synchronized(lock) {
                        val cur = metaMap[m.fileName]
                        if (cur != null) {
                            metaMap[m.fileName] = cur.copy(
                                isDark = isDark,
                                timeBucket = bucket,
                                skyLuma = skyLuma,
                                dHash = dh,
                                moodScored = true
                            )
                            changed = true
                        }
                    }
                } catch (_: Throwable) {}
            }
            if (changed) {
                synchronized(lock) { saveStateLocked() }
                notifyListeners()
            }
        }
    }

    private fun pruneVaultLocked() {
        if (metaMap.size <= TARGET_VAULT_SIZE) return
        val removable = metaMap.values
            .filter { !it.isFavorite && it.fileName != currentFileName }
            .sortedWith(compareByDescending<PhotoMeta> { it.seen }.thenBy { it.addedAt })
        var excess = metaMap.size - TARGET_VAULT_SIZE
        for (m in removable) {
            if (excess <= 0) break
            metaMap.remove(m.fileName)
            try { File(vaultDir, m.fileName).delete() } catch (_: Throwable) {}
            excess--
        }
    }

    // ==================== HTTP HELPERS ====================

    private fun httpGetText(urlStr: String, headers: Map<String, String> = emptyMap()): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                for ((k, v) in headers) setRequestProperty(k, v)
            }
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun httpStatus(urlStr: String, headers: Map<String, String> = emptyMap()): Int {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 12_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                for ((k, v) in headers) setRequestProperty(k, v)
            }
            conn.responseCode
        } catch (_: Throwable) {
            -1
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 25_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
            }
            if (conn.responseCode != 200) return null
            val maxBytes = 18 * 1024 * 1024
            if (conn.contentLengthLong > maxBytes) return null
            val bytes = BufferedInputStream(conn.inputStream).use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16_384)
                var total = 0
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    total += r
                    if (total > maxBytes) return null
                    out.write(buf, 0, r)
                }
                out.toByteArray()
            }
            if (bytes.size < 16_000) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (maxDim / (sample * 2) >= 3200) sample *= 2

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    // ==================== PERSISTENCE ====================

    private fun loadState() {
        synchronized(lock) {
            try {
                if (seenFile.exists()) {
                    seenFile.readLines().forEach { if (it.isNotBlank()) seenIds.add(it.trim()) }
                }
            } catch (_: Throwable) {}
            try {
                if (seenHashesFile.exists()) {
                    seenHashesFile.readLines().forEach { line ->
                        line.trim().toLongOrNull()?.let { if (it != 0L) seenHashes.add(it) }
                    }
                }
            } catch (_: Throwable) {}
            try {
                if (bannedFile.exists()) {
                    bannedFile.readLines().forEach { if (it.isNotBlank()) bannedIds.add(it.trim()) }
                }
            } catch (_: Throwable) {}
            try {
                if (metaFile.exists()) {
                    val arr = JSONArray(metaFile.readText())
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val fn = o.optString("fn", "")
                        if (fn.isBlank()) continue
                        val fav = o.optBoolean("fav", false)
                        val file = if (fav && File(favDir, fn).exists()) File(favDir, fn) else File(vaultDir, fn)
                        if (!file.exists() || file.length() < 2048L) continue
                        val srcName = o.optString("src", "Gallery")
                        val isDk = o.optBoolean("dark", false)
                        val defBucket = when {
                            srcName == "NASA" || srcName == "ESA Webb" || isDk -> "NIGHT"
                            else -> "DAY"
                        }
                        metaMap[fn] = PhotoMeta(
                            fileName = fn,
                            id = o.optString("id", fn),
                            source = srcName,
                            title = o.optString("title", "4K Photo"),
                            isDark = isDk,
                            seen = o.optBoolean("seen", false),
                            isFavorite = fav,
                            addedAt = o.optLong("ts", 0L),
                            timeBucket = o.optString("bucket", defBucket),
                            skyLuma = o.optDouble("sky", if (isDk) 0.22 else 0.55).toFloat(),
                            dHash = o.optLong("dh", 0L),
                            moodScored = o.optBoolean("ms", o.has("sky"))
                        )
                    }
                }
            } catch (_: Throwable) {}
            try {
                if (recentFilesFile.exists()) {
                    recentFilesFile.readLines().forEach { line ->
                        val fn = line.trim()
                        if (fn.isNotBlank() && metaMap.containsKey(fn)) {
                            recentFileNames.addLast(fn)
                        }
                    }
                    while (recentFileNames.size > 120) recentFileNames.removeFirst()
                }
            } catch (_: Throwable) {}
        }
    }

    private fun writeTextAtomic(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(content)
            if (!tmp.renameTo(target)) {
                target.writeText(content)
                tmp.delete()
            }
        } catch (_: Throwable) {
            try { tmp.delete() } catch (_: Throwable) {}
        }
    }

    private fun saveStateLocked() {
        try {
            val arr = JSONArray()
            for (m in metaMap.values) {
                arr.put(
                    JSONObject()
                        .put("fn", m.fileName)
                        .put("id", m.id)
                        .put("src", m.source)
                        .put("title", m.title)
                        .put("dark", m.isDark)
                        .put("seen", m.seen)
                        .put("fav", m.isFavorite)
                        .put("ts", m.addedAt)
                        .put("bucket", m.timeBucket)
                        .put("sky", m.skyLuma.toDouble())
                        .put("dh", m.dHash)
                        .put("ms", m.moodScored)
                )
            }
            writeTextAtomic(metaFile, arr.toString())
        } catch (_: Throwable) {}
        writeTextAtomic(seenFile, seenIds.joinToString("\n"))
        writeTextAtomic(seenHashesFile, seenHashes.joinToString("\n"))
        writeTextAtomic(bannedFile, bannedIds.joinToString("\n"))
        writeTextAtomic(recentFilesFile, recentFileNames.joinToString("\n"))
    }
}
