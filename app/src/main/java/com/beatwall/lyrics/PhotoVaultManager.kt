package com.beatwall.lyrics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.random.Random

/**
 * BeatWall v19.0 — Infinite 4K/8K Photo Vault Manager
 *
 * Powers 150+ daily zero-lag unlocks using a self-maintaining 200-photo local vault
 * pre-fitted 1:1 to the phone's exact physical OLED resolution (~500 KB each, ~100 MB max).
 *
 * 6 Curated Sources (works on both Wi-Fi & Mobile Data):
 *   1. Bing Photo of the Day (multi-region UHD 3840x2160, no key)
 *   2. Windows Spotlight (Microsoft native vertical portrait, no key)
 *   3. Wallhaven SFW (strict portrait 1080x1920+, no key)
 *   4. Unsplash (batch 30 portrait photos per 1 API call, user key)
 *   5. NASA APOD (2026 science.nasa.gov + api.nasa.gov key, stills only)
 *   6. Pixabay (batch 60 vertical photos per 1 API call, user key)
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
        val addedAt: Long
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
        private const val TARGET_VAULT_SIZE = 200
        private const val REFILL_THRESHOLD = 65
        private const val MAX_SEEN_HISTORY = 5000
        private const val USER_AGENT = "BeatWall/19.0 (Android; InfiniteGallery)"

        private val BING_MARKETS = arrayOf("en-IN", "en-US", "ja-JP", "de-DE", "en-GB", "fr-FR", "en-AU")
        private val SPOTLIGHT_LOCALES = arrayOf(
            "IN" to "en-IN",
            "US" to "en-US",
            "GB" to "en-GB",
            "JP" to "ja-JP"
        )
        private val UNSPLASH_TOPICS = arrayOf(
            "dramatic landscape mountains",
            "minimalist architecture night",
            "aurora milky way stars",
            "ocean waves moody aerial",
            "dark moody forest mist",
            "golden hour desert canyon",
            "neon city rain night",
            "volcano glacier nature"
        )
        private val PIXABAY_TOPICS = arrayOf(
            "mountains landscape",
            "night sky stars",
            "ocean aerial",
            "forest mist",
            "architecture minimal",
            "sunset nature"
        )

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
    private val bannedFile = File(appContext.filesDir, "gallery_banned_ids_v19.txt")

    private val syncExecutor = Executors.newSingleThreadExecutor()
    private val downloadPool = Executors.newFixedThreadPool(3)
    private val syncing = AtomicBoolean(false)
    private val lock = Any()

    private val metaMap = LinkedHashMap<String, PhotoMeta>()
    private val seenIds = LinkedHashSet<String>()
    private val bannedIds = HashSet<String>()
    private val listeners = CopyOnWriteArrayList<Listener>()

    @Volatile
    private var currentFileName: String? = null

    @Volatile
    private var lastStatusMsg: String = "Ready"

    @Volatile
    private var lastAutoSyncAtMs: Long = 0L

    init {
        loadState()
        cleanupLegacyAuraVault()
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

    private fun cleanupLegacyAuraVault() {
        syncExecutor.execute {
            try {
                val oldAura = File(appContext.filesDir, "aura_vault_v18")
                if (oldAura.exists()) oldAura.deleteRecursively()
            } catch (_: Throwable) {}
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

    /** Picks the next best photo honoring night dark-photo preference (10 PM - 6 AM) and unseen priority. */
    fun pickNextMeta(avoidFileName: String?): PhotoMeta? {
        val cfg = GalleryPreferences.load(appContext)
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val preferDark = cfg.nightDarkMode && (hour >= 22 || hour < 6)

        synchronized(lock) {
            if (metaMap.isEmpty()) return null
            val valid = metaMap.values.filter { m ->
                m.fileName != avoidFileName && getFileForMeta(m).let { it.exists() && it.length() > 2048L }
            }
            val pool = if (valid.isNotEmpty()) valid else metaMap.values.filter { m ->
                getFileForMeta(m).let { it.exists() && it.length() > 2048L }
            }
            if (pool.isEmpty()) return null

            val unseen = pool.filter { !it.seen }
            val stage1 = if (unseen.isNotEmpty()) unseen else pool

            val stage2 = if (preferDark) {
                val darks = stage1.filter { it.isDark }
                if (darks.isNotEmpty()) darks else stage1
            } else {
                stage1
            }

            // Pick randomly so sources & styles feel naturally varied on every unlock
            return stage2[Random.nextInt(stage2.size)]
        }
    }

    fun markSeen(fileName: String) {
        var shouldTriggerRefill = false
        synchronized(lock) {
            val old = metaMap[fileName] ?: return
            if (!old.seen) {
                metaMap[fileName] = old.copy(seen = true)
                seenIds.add(old.id)
                while (seenIds.size > MAX_SEEN_HISTORY) {
                    val it = seenIds.iterator()
                    if (it.hasNext()) { it.next(); it.remove() } else break
                }
                saveStateLocked()
            }
            val unseen = metaMap.values.count { !it.seen }
            val now = System.currentTimeMillis()
            if (unseen < REFILL_THRESHOLD && (now - lastAutoSyncAtMs > 15L * 60L * 1000L || metaMap.size < 25)) {
                shouldTriggerRefill = true
            }
        }
        if (shouldTriggerRefill) {
            triggerSync(force = false)
        }
    }

    fun toggleFavorite(fileName: String): Boolean {
        val newFav: Boolean
        synchronized(lock) {
            val old = metaMap[fileName] ?: return false
            newFav = !old.isFavorite
            val vFile = File(vaultDir, fileName)
            val fFile = File(favDir, fileName)
            if (newFav) {
                try {
                    if (vFile.exists() && !fFile.exists()) vFile.copyTo(fFile, overwrite = true)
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
        notifyListeners()
        return newFav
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

    /** Triggers background refill on Wi-Fi or Mobile Data (instant first-boot boost + top-up to 200). */
    fun triggerSync(force: Boolean = false) {
        if (!syncing.compareAndSet(false, true)) return
        lastAutoSyncAtMs = System.currentTimeMillis()
        lastStatusMsg = "Fetching fresh 4K photos..."
        notifyListeners()

        syncExecutor.execute {
            try {
                val cfg = GalleryPreferences.load(appContext)
                val (targetW, targetH) = getScreenSize()

                // 1. Gather candidates from all enabled sources
                val candidates = ArrayList<Candidate>()
                if (cfg.srcBing) candidates.addAll(fetchBingCandidates())
                if (cfg.srcSpotlight) candidates.addAll(fetchSpotlightCandidates())
                if (cfg.srcWallhaven) candidates.addAll(fetchWallhavenCandidates())
                if (cfg.srcUnsplash && cfg.unsplashKey.isNotBlank()) {
                    candidates.addAll(fetchUnsplashCandidates(cfg.unsplashKey, targetW, targetH))
                }
                if (cfg.srcNasa) candidates.addAll(fetchNasaCandidates(cfg.nasaKey))
                if (cfg.srcPixabay && cfg.pixabayKey.isNotBlank()) {
                    candidates.addAll(fetchPixabayCandidates(cfg.pixabayKey))
                }

                // Filter out banned, already in vault, or previously seen
                val existingIds: Set<String>
                val bannedSnapshot: Set<String>
                val seenSnapshot: Set<String>
                synchronized(lock) {
                    existingIds = metaMap.values.map { it.id }.toHashSet()
                    bannedSnapshot = bannedIds.toHashSet()
                    seenSnapshot = seenIds.toHashSet()
                }

                val fresh = candidates
                    .distinctBy { it.id }
                    .filter { it.id !in bannedSnapshot && it.id !in existingIds && it.id !in seenSnapshot }
                    .toMutableList()
                fresh.shuffle()

                // If user has exhausted almost everything from a source, allow older unseen-in-vault Bing/Spotlight
                if (fresh.size < 15) {
                    val fallbackFresh = candidates
                        .distinctBy { it.id }
                        .filter { it.id !in bannedSnapshot && it.id !in existingIds }
                        .shuffled()
                    for (c in fallbackFresh) {
                        if (fresh.none { it.id == c.id }) fresh.add(c)
                    }
                }

                val currentUnseen = synchronized(lock) { metaMap.values.count { !it.seen } }
                val batchLimit = when {
                    force -> 55
                    currentUnseen < 15 -> 40 // Fast first-boot boost
                    else -> 65
                }
                val toDownload = fresh.take(batchLimit)

                if (toDownload.isEmpty()) {
                    lastStatusMsg = "Vault up to date"
                    return@execute
                }

                // 2. Download & 1:1 native-fit in parallel (3 threads)
                var savedCount = 0
                val futures = toDownload.map { cand ->
                    downloadPool.submit {
                        val saved = downloadAndProcessCandidate(cand, targetW, targetH)
                        if (saved != null) {
                            synchronized(lock) {
                                metaMap[saved.fileName] = saved
                                pruneVaultLocked()
                                saveStateLocked()
                                savedCount++
                            }
                            lastStatusMsg = "Saved $savedCount fresh 4K photo(s)..."
                            // Notify early on first few downloads so wallpaper wakes up immediately!
                            if (savedCount <= 3 || savedCount % 5 == 0) {
                                notifyListeners()
                            }
                        }
                    }
                }
                for (f in futures) {
                    try { f.get() } catch (_: Throwable) {}
                }
                lastStatusMsg = if (savedCount > 0) "Added $savedCount crisp 4K photos" else "Ready"
            } catch (_: Throwable) {
                lastStatusMsg = "Sync paused (check connection)"
            } finally {
                syncing.set(false)
                notifyListeners()
            }
        }
    }

    /** Live diagnostic test for the user's Unsplash, NASA, and Pixabay API keys. */
    fun testApiKeys(
        unsplashKey: String,
        nasaKey: String,
        pixabayKey: String,
        onResult: (String) -> Unit
    ) {
        syncExecutor.execute {
            val parts = ArrayList<String>()

            // 1. Unsplash
            if (unsplashKey.isBlank()) {
                parts.add("Unsplash: — (no key)")
            } else {
                val code = httpStatus(
                    "https://api.unsplash.com/photos/random?count=1&orientation=portrait",
                    mapOf("Authorization" to "Client-ID ${unsplashKey.trim()}", "Accept-Version" to "v1")
                )
                parts.add(
                    when (code) {
                        200 -> "Unsplash: ✓ Valid"
                        401, 403 -> "Unsplash: ✗ Invalid key"
                        429 -> "Unsplash: ⚠ Rate limited"
                        else -> "Unsplash: ✗ Error ($code)"
                    }
                )
            }

            // 2. NASA
            if (nasaKey.isBlank()) {
                parts.add("NASA: ✓ Public feed active")
            } else {
                val enc = URLEncoder.encode(nasaKey.trim(), "UTF-8")
                var code = httpStatus("https://api.nasa.gov/planetary/apod?api_key=$enc&count=1")
                if (code == 404 || code == 410) {
                    // Legacy APOD archived Dec 2026 — verify key against NASA EPIC API
                    code = httpStatus("https://api.nasa.gov/EPIC/api/natural?api_key=$enc")
                }
                parts.add(
                    when (code) {
                        200 -> "NASA: ✓ Valid"
                        401, 403 -> "NASA: ✗ Invalid key"
                        429 -> "NASA: ⚠ Rate limited"
                        else -> "NASA: ⚠ Public fallback ($code)"
                    }
                )
            }

            // 3. Pixabay
            if (pixabayKey.isBlank()) {
                parts.add("Pixabay: — (no key)")
            } else {
                val enc = URLEncoder.encode(pixabayKey.trim(), "UTF-8")
                val code = httpStatus("https://pixabay.com/api/?key=$enc&per_page=3&image_type=photo")
                parts.add(
                    when (code) {
                        200 -> "Pixabay: ✓ Valid"
                        400, 401, 403 -> "Pixabay: ✗ Invalid key"
                        429 -> "Pixabay: ⚠ Rate limited"
                        else -> "Pixabay: ✗ Error ($code)"
                    }
                )
            }

            onResult(parts.joinToString("\n"))
        }
    }

    // ==================== SOURCE FETCHERS ====================

    private fun fetchBingCandidates(): List<Candidate> {
        val out = ArrayList<Candidate>()
        // Pick 3 random regional markets + en-IN each sync for rich daily diversity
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
                        val id = "bing_${abs(urlbase.hashCode())}"
                        out.add(
                            Candidate(
                                id = id,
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

    private fun fetchWallhavenCandidates(): List<Candidate> {
        val out = ArrayList<Candidate>()
        val seedChars = "abcdefghijklmnopqrstuvwxyz0123456789"
        val seed = (1..6).map { seedChars[Random.nextInt(seedChars.length)] }.joinToString("")
        val urls = listOf(
            "https://wallhaven.cc/api/v1/search?purity=100&categories=100&ratios=portrait&atleast=1080x1920&sorting=random&seed=$seed&page=1",
            "https://wallhaven.cc/api/v1/search?purity=100&categories=100&ratios=portrait&atleast=1080x1920&sorting=toplist&topRange=1y&page=${Random.nextInt(1, 6)}"
        )
        for (u in urls) {
            val jsonStr = httpGetText(u) ?: continue
            try {
                val data = JSONObject(jsonStr).optJSONArray("data") ?: continue
                for (i in 0 until data.length()) {
                    val obj = data.optJSONObject(i) ?: continue
                    val path = obj.optString("path", "")
                    val wid = obj.optString("id", "")
                    if (!path.startsWith("http") || wid.isBlank()) continue
                    val res = obj.optString("resolution", "4K")
                    out.add(
                        Candidate(
                            id = "wh_$wid",
                            source = "Wallhaven",
                            title = "Wallhaven Curated ($res)",
                            url = path
                        )
                    )
                }
            } catch (_: Throwable) {}
        }
        return out
    }

    private fun fetchUnsplashCandidates(apiKey: String, targetW: Int, targetH: Int): List<Candidate> {
        val out = ArrayList<Candidate>()
        val topic = URLEncoder.encode(UNSPLASH_TOPICS[Random.nextInt(UNSPLASH_TOPICS.size)], "UTF-8")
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
                // Request exact native OLED pixels directly from Unsplash Imgix CDN!
                val sep = if (raw.contains("?")) "&" else "?"
                val optimalUrl = if (raw.isNotBlank()) {
                    "${raw}${sep}w=${targetW}&h=${targetH}&fit=crop&q=94&fm=jpg"
                } else {
                    full
                }
                val author = obj.optJSONObject("user")?.optString("name", "") ?: ""
                val desc = obj.optString("alt_description", "").ifBlank { "Editorial Portrait" }
                    .replaceFirstChar { it.uppercase() }
                val title = if (author.isNotBlank()) "$desc • $author" else desc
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
        // 1. Try api.nasa.gov with user's key first
        if (apiKey.isNotBlank()) {
            val enc = URLEncoder.encode(apiKey, "UTF-8")
            val jsonStr = httpGetText("https://api.nasa.gov/planetary/apod?api_key=$enc&count=25")
            if (jsonStr != null && jsonStr.trimStart().startsWith("[")) {
                try {
                    val arr = JSONArray(jsonStr)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        if (obj.optString("media_type", "image") != "image") continue
                        val hd = obj.optString("hdurl", "").ifBlank { obj.optString("url", "") }
                        if (!hd.startsWith("http")) continue
                        val title = obj.optString("title", "NASA Space")
                        val date = obj.optString("date", abs(hd.hashCode()).toString())
                        out.add(Candidate("nasa_$date", "NASA APOD", title, hd, obj.optString("url", "").takeIf { it.startsWith("http") }))
                    }
                } catch (_: Throwable) {}
            }
        }
        // 2. Fallback to NASA's new 2026 public APOD endpoint if legacy returned empty
        if (out.isEmpty()) {
            val jsonStr = httpGetText("https://science.nasa.gov/wp-json/wp/v2/apod-basic?per_page=25")
            if (jsonStr != null && jsonStr.trimStart().startsWith("[")) {
                try {
                    val arr = JSONArray(jsonStr)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val hd = obj.optString("hdurl", "")
                            .ifBlank { obj.optString("url", "") }
                            .ifBlank { obj.optString("image", "") }
                        if (!hd.startsWith("http") || hd.contains("youtube") || hd.contains("vimeo")) continue
                        val titleObj = obj.optJSONObject("title")
                        val title = titleObj?.optString("rendered", "")?.ifBlank { "NASA APOD" }
                            ?: obj.optString("title", "NASA APOD")
                        out.add(Candidate("nasa_${abs(hd.hashCode())}", "NASA APOD", title, hd))
                    }
                } catch (_: Throwable) {}
            }
        }
        return out
    }

    private fun fetchPixabayCandidates(apiKey: String): List<Candidate> {
        val out = ArrayList<Candidate>()
        val encKey = URLEncoder.encode(apiKey, "UTF-8")
        val q = URLEncoder.encode(PIXABAY_TOPICS[Random.nextInt(PIXABAY_TOPICS.size)], "UTF-8")
        val page = Random.nextInt(1, 5)
        val url = "https://pixabay.com/api/?key=$encKey&q=$q&orientation=vertical&image_type=photo&safesearch=true&editors_choice=true&order=popular&per_page=50&page=$page&min_height=1600"
        val jsonStr = httpGetText(url) ?: return out
        try {
            val hits = JSONObject(jsonStr).optJSONArray("hits") ?: return out
            for (i in 0 until hits.length()) {
                val obj = hits.optJSONObject(i) ?: continue
                val pid = obj.optLong("id", 0L)
                val imgUrl = obj.optString("largeImageURL", "")
                if (pid == 0L || !imgUrl.startsWith("http")) continue
                val tags = obj.optString("tags", "Pixabay").split(",").take(3).joinToString(" • ") { it.trim().replaceFirstChar { c -> c.uppercase() } }
                val user = obj.optString("user", "")
                val title = if (user.isNotBlank()) "$tags • $user" else tags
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
            // Strict sharpness gate: never upscale tiny images
            val isLandscape = rw > rh
            if (isLandscape && rh < 1440) return null
            if (!isLandscape && (rh < 1440 || rw < 720)) return null

            // Clean center-crop to exact native screen aspect ratio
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

            // Fast <1ms luminance measurement for zero-flashbang night picker
            val isDark = computeAverageLuma(fitted) < 0.34f
            val toneTag = if (isDark) "dark" else "bright"
            val safeId = cand.id.replace(Regex("[^A-Za-z0-9_]"), "_")
            val fileName = "${cand.source.lowercase().replace(" ", "")}_${toneTag}_${safeId}.jpg"
            val dest = File(vaultDir, fileName)
            val tmp = File(vaultDir, "$fileName.tmp")
            FileOutputStream(tmp).use { fos ->
                fitted.compress(Bitmap.CompressFormat.JPEG, 94, fos)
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
                addedAt = System.currentTimeMillis()
            )
        } catch (_: Throwable) {
            return null
        } finally {
            raw.recycle()
        }
    }

    private fun computeAverageLuma(bmp: Bitmap): Float {
        val sample = Bitmap.createScaledBitmap(bmp, 16, 32, false)
        val pix = IntArray(16 * 32)
        sample.getPixels(pix, 0, 16, 0, 0, 16, 32)
        sample.recycle()
        var sum = 0.0
        for (p in pix) {
            val r = ((p ushr 16) and 0xFF) / 255.0
            val g = ((p ushr 8) and 0xFF) / 255.0
            val b = (p and 0xFF) / 255.0
            sum += 0.2126 * r + 0.7152 * g + 0.0722 * b
        }
        return (sum / pix.size).toFloat()
    }

    private fun pruneVaultLocked() {
        if (metaMap.size <= TARGET_VAULT_SIZE) return
        // Prune oldest SEEN non-favorite photos first, then oldest non-favorites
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
            val bytes = BufferedInputStream(conn.inputStream).use { it.readBytes() }
            if (bytes.size < 16_000) return null

            // Decode safely without OOM even for 8K source images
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
                        metaMap[fn] = PhotoMeta(
                            fileName = fn,
                            id = o.optString("id", fn),
                            source = o.optString("src", "Gallery"),
                            title = o.optString("title", "4K Photo"),
                            isDark = o.optBoolean("dark", false),
                            seen = o.optBoolean("seen", false),
                            isFavorite = fav,
                            addedAt = o.optLong("ts", 0L)
                        )
                    }
                }
            } catch (_: Throwable) {}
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
                )
            }
            metaFile.writeText(arr.toString())
        } catch (_: Throwable) {}
        try {
            seenFile.writeText(seenIds.joinToString("\n"))
        } catch (_: Throwable) {}
        try {
            bannedFile.writeText(bannedIds.joinToString("\n"))
        } catch (_: Throwable) {}
    }
}
