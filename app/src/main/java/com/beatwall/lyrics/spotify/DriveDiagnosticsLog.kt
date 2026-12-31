package com.beatwall.lyrics.spotify

import android.app.UiModeManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.os.Environment
import android.provider.MediaStore
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import com.beatwall.lyrics.AuraPreferences
import com.beatwall.lyrics.BeatWallHealthSnapshot
import com.beatwall.lyrics.LocationStore
import com.beatwall.lyrics.MediaListenerService
import com.beatwall.lyrics.MediaSessionTracker
import com.beatwall.lyrics.WeatherClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.EnumMap
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class DiagChannel(val label: String, val fileName: String) {
    DRIVE("Drive & Android Auto", "diag_drive.log"),
    LYRICS("Lyrics & Sync", "diag_lyrics.log"),
    WALLPAPER("Wallpaper & Biomes", "diag_wallpaper.log"),
    BRAIN("Spotify & Music Brain", "diag_brain.log"),
    CRASHES("Crashes & Fatal Errors", "diag_crashes.log")
}

/**
 * BeatWall v31.5.5 — Modular Diagnostics Black-Box 2.0.
 *
 * - 350 events/channel, 500-char detail cap (no aggressive mid-message clipping).
 * - Consecutive duplicate spam collapsing (x2, x3, ...).
 * - Auto app-version stamp ([APP_START] vX.Y.Z) on process boot / upgrade.
 * - 1-Tap issue bookmark (markIssueNow) across all channels.
 * - Automatic Health Scorecard + Key Issues summary header.
 * - Complete-line-safe Copy Clean (<= 15,000 chars, newest preserved) + Full .txt Export.
 * - Noise-filtered System Logcat reader (keeps warnings/errors/BeatWall, never chops mid-word).
 * - Full secret scrubbing (Bearer tokens, Gemini AIza keys, Groq gsk_ keys, URL key params).
 */
object DriveDiagnosticsLog {

    private const val MAX_EVENTS_PER_CHANNEL = 350
    private const val MAX_DETAIL_CHARS = 500
    private const val MAX_CRASH_BYTES = 32_768
    private const val MAX_COPY_CHARS = 15_000
    private const val DEDUP_WINDOW_MS = 60_000L
    private const val EXPORT_DIR_NAME = "diag_logs"
    private const val EXPORT_MAX_AGE_MS = 24L * 60L * 60L * 1000L

    private val lock = Any()
    private val crashHandlerInstalled = AtomicBoolean(false)
    private val appStartStamped = AtomicBoolean(false)

    private val bearerScrubRegex = Regex("""Bearer\s+[A-Za-z0-9._\-~+/]+=*""", RegexOption.IGNORE_CASE)
    private val geminiKeyScrubRegex = Regex("""AIza[0-9A-Za-z_\-]{20,}""")
    private val groqKeyScrubRegex = Regex("""gsk_[0-9A-Za-z_\-]{16,}""")
    private val urlKeyParamRegex = Regex("""([?&](?:key|api_key|token|client_secret)=)[^&\s]+""", RegexOption.IGNORE_CASE)
    private val repeatSuffixRegex = Regex("""\s+\(x(\d+)\)$""")

    private val noisyLogcatMarkers = listOf(
        "VRI[",
        "BLASTBufferQueue",
        "InsetsController",
        "InsetsSourceConsumer",
        "ImeFocusController",
        "BufferQueueProducer",
        "SurfaceComposerClient",
        "D/HWUI",
        "I/HWUI",
        "Choreographer",
        "WindowOnBackDispatcher",
        "NativeCustomFrequencyManager",
        "ViewRootImpl",
        "DecorView",
        "ScrollView",
        "AbsListView",
        "InputTransport",
        "WindowManagerGlobal",
        "I/Toast",
        "ViewPostIme",
        "Access denied finding property",
        "Creating surface for consumer",
        "Relayout returned:",
        "Kumiho",
        "ImeTracker",
        "WallpaperService"
    )

    private val signalLogcatMarkers = listOf(
        "BeatWall",
        "beatwall",
        "Spotify",
        "AiDj",
        "AndroidRuntime",
        "MediaSession",
        "MediaBrowser",
        "AudioTrack",
        "AudioManager",
        "Visualizer",
        "OkHttp",
        "FATAL EXCEPTION"
    )

    private val issueKeywords = listOf(
        "[AI_ERR]",
        "[CRASH]",
        "[MARK]",
        "[QUOTA_429]",
        "[AUTH_EXPIRED]",
        "ALL_FAILED",
        "SKIP_4_BG",
        "[OFFLINE_FALLBACK]",
        "ok=false",
        "_tooFew",
        "tier=Skip",
        "tier=Local_fallback"
    )

    private val rollDtRegex = Regex("""dt=(\d+)ms""")

    private class ChannelState {
        val ring = ArrayDeque<String>(MAX_EVENTS_PER_CHANNEL + 8)
        var loadedFromDisk = false
        var dirty = false
        var lastFlushMs = 0L
        var lastTag = ""
        var lastDetail = ""
        var lastEventMs = 0L
        var lastRepeatCount = 1
    }

    private val channels = EnumMap<DiagChannel, ChannelState>(DiagChannel::class.java).apply {
        for (ch in DiagChannel.values()) {
            put(ch, ChannelState())
        }
    }

    private val ioExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "BeatWall-BlackBox").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    private val timeFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    }

    private fun scrubSecrets(text: String): String {
        return text
            .replace(bearerScrubRegex, "Bearer [REDACTED]")
            .replace(geminiKeyScrubRegex, "AIza[REDACTED]")
            .replace(groqKeyScrubRegex, "gsk_[REDACTED]")
            .replace(urlKeyParamRegex, "$1[REDACTED]")
    }

    private fun sanitize(text: String): String =
        scrubSecrets(text.replace('\n', ' ').replace('\r', ' '))

    fun installCrashHandler(context: Context) {
        val appCtx = context.applicationContext
        stampAppStartIfNeeded(appCtx)
        if (!crashHandlerInstalled.compareAndSet(false, true)) return
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val ts = (timeFmt.get() ?: SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)).format(Date())
                val pkgInfo = try {
                    appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
                } catch (_: Throwable) {
                    null
                }
                val verName = pkgInfo?.versionName ?: "?"
                val verCode = try { pkgInfo?.longVersionCode ?: 0L } catch (_: Throwable) { 0L }
                val sb = StringBuilder(3072)
                sb.append("=== CRASH ").append(ts)
                    .append(" v").append(verName).append(" (").append(verCode).append(")")
                    .append(" thread=").append(thread.name).append(" ===\n")
                sb.append(throwable.javaClass.name).append(": ")
                    .append(sanitize(throwable.message ?: "")).append('\n')
                val frames = throwable.stackTrace
                val limit = minOf(frames.size, 40)
                for (i in 0 until limit) {
                    sb.append("  at ").append(frames[i].toString()).append('\n')
                }
                val cause = throwable.cause
                if (cause != null) {
                    sb.append("Caused by: ").append(cause.javaClass.name).append(": ")
                        .append(sanitize(cause.message ?: "")).append('\n')
                    val cFrames = cause.stackTrace
                    val cLimit = minOf(cFrames.size, 15)
                    for (i in 0 until cLimit) {
                        sb.append("  at ").append(cFrames[i].toString()).append('\n')
                    }
                }
                sb.append('\n')
                val f = File(appCtx.filesDir, DiagChannel.CRASHES.fileName)
                val existing = if (f.exists()) try { f.readText() } catch (_: Throwable) { "" } else ""
                val combined = (existing + sb.toString()).takeLast(MAX_CRASH_BYTES)
                f.writeText(combined)
            } catch (_: Throwable) {
            }
            prev?.uncaughtException(thread, throwable)
        }
    }

    private fun stampAppStartIfNeeded(appCtx: Context) {
        if (!appStartStamped.compareAndSet(false, true)) return
        val pkgInfo = try {
            appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
        } catch (_: Throwable) {
            null
        }
        val verName = pkgInfo?.versionName ?: "?"
        val verCode = try { pkgInfo?.longVersionCode ?: 0L } catch (_: Throwable) { 0L }
        val msg = "v$verName ($verCode) · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        record(appCtx, "APP_START", msg, flushNow = true, channel = DiagChannel.BRAIN)
        record(appCtx, "APP_START", msg, flushNow = true, channel = DiagChannel.DRIVE)
        ioExec.execute { cleanupOldExports(appCtx) }
    }

    fun getLastDriveSummary(context: Context): String {
        val appCtx = context.applicationContext
        val brainLines = readChannelSnapshot(appCtx, DiagChannel.BRAIN)
        val driveLines = readChannelSnapshot(appCtx, DiagChannel.DRIVE)
        val lastRoll = brainLines.lastOrNull { it.contains("[ROLL]") }
            ?: driveLines.lastOrNull { it.contains("[ROLL]") }
        val lastHandoff = driveLines.lastOrNull { it.contains("[AA_AUTOPLAY]") }
        val crashRaw = readCrashHistory(appCtx).trim()
        val crashCount = if (crashRaw.isBlank()) 0 else crashRaw.lines().count { it.startsWith("===") }
        val rollText = if (lastRoll != null) {
            val dna = Regex("dna='([^']*)'").find(lastRoll)?.groupValues?.getOrNull(1).orEmpty().ifBlank { "BeatFlow" }
            val tracks = Regex("tracks=(\\d+)").find(lastRoll)?.groupValues?.getOrNull(1).orEmpty()
            val dtMs = rollDtRegex.find(lastRoll)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            val ok = lastRoll.contains("ok=true")
            val dtStr = if (dtMs > 0L) String.format(Locale.US, "%.1fs", dtMs / 1000.0) else "—"
            val status = if (ok) "OK" else "Pending/Retry"
            "$dna · ${tracks.ifBlank { "?" }} tracks · $dtStr ($status)"
        } else {
            "No rolls recorded yet"
        }
        val handoffText = if (lastHandoff != null) {
            lastHandoff.substringAfter("[AA_AUTOPLAY] ").trim().take(64)
        } else {
            "No recent AA handoff"
        }
        return "Last Roll: $rollText\nAA Handoff: $handoffText\nCrashes: $crashCount"
    }

    fun markIssueNow(context: Context, note: String = "") {
        val appCtx = context.applicationContext
        val detail = if (note.isNotBlank()) ">>> $note" else ">>> User marked issue moment"
        for (ch in DiagChannel.values()) {
            if (ch != DiagChannel.CRASHES) {
                record(appCtx, "MARK", detail, flushNow = true, channel = ch)
            }
        }
    }

    fun record(
        context: Context?,
        tag: String,
        detail: String,
        flushNow: Boolean = false,
        channel: DiagChannel = DiagChannel.DRIVE
    ) {
        val appCtx = context?.applicationContext
        val now = System.currentTimeMillis()
        val ts = timeFmt.get()?.format(Date(now)) ?: ""
        val safeDetail = sanitize(detail).take(MAX_DETAIL_CHARS)
        val line = "$ts [$tag] $safeDetail"
        var shouldFlush = false
        synchronized(lock) {
            val st = channels[channel] ?: return
            if (!st.loadedFromDisk && appCtx != null) {
                loadFromDiskLocked(appCtx, channel, st)
            }
            // Collapse consecutive identical spam within DEDUP_WINDOW_MS into "(xN)"
            if (st.ring.isNotEmpty() &&
                st.lastTag == tag &&
                st.lastDetail == safeDetail &&
                (now - st.lastEventMs) in 0L..DEDUP_WINDOW_MS
            ) {
                st.lastRepeatCount += 1
                st.lastEventMs = now
                val base = st.ring.removeLast().replace(repeatSuffixRegex, "")
                st.ring.addLast("$base (x${st.lastRepeatCount})")
            } else {
                if (st.ring.size >= MAX_EVENTS_PER_CHANNEL) {
                    st.ring.removeFirst()
                }
                st.ring.addLast(line)
                st.lastTag = tag
                st.lastDetail = safeDetail
                st.lastEventMs = now
                st.lastRepeatCount = 1
            }
            st.dirty = true
            if (appCtx != null && (flushNow || now - st.lastFlushMs >= 4_000L)) {
                st.lastFlushMs = now
                shouldFlush = true
            }
        }
        if (shouldFlush && appCtx != null) {
            scheduleFlush(appCtx, channel)
        }
    }

    fun clear(context: Context, channel: DiagChannel? = null) {
        val appCtx = context.applicationContext
        val targets = if (channel != null) listOf(channel) else DiagChannel.values().toList()
        synchronized(lock) {
            for (ch in targets) {
                val st = channels[ch] ?: continue
                st.ring.clear()
                st.loadedFromDisk = true
                st.dirty = false
                st.lastTag = ""
                st.lastDetail = ""
                st.lastRepeatCount = 1
            }
        }
        ioExec.execute {
            for (ch in targets) {
                try {
                    File(appCtx.filesDir, ch.fileName).delete()
                } catch (_: Throwable) {
                }
            }
            if (channel == null) {
                try {
                    val dir = File(appCtx.cacheDir, EXPORT_DIR_NAME)
                    if (dir.exists()) dir.listFiles()?.forEach { it.delete() }
                } catch (_: Throwable) {
                }
                appStartStamped.set(false)
                stampAppStartIfNeeded(appCtx)
            }
        }
    }

    fun buildShareableReport(
        context: Context,
        channel: DiagChannel = DiagChannel.DRIVE,
        forFileExport: Boolean = false
    ): String {
        val appCtx = context.applicationContext
        val snapshot: List<String> = readChannelSnapshot(appCtx, channel)
        val sb = StringBuilder(8192)
        appendCommonHeader(appCtx, sb, channel.label)
        appendChannelStatusLine(appCtx, sb, channel)

        if (channel == DiagChannel.CRASHES) {
            val crashText = readCrashHistory(appCtx)
            sb.append("\n--- Fatal Crash History ---\n")
            if (crashText.isBlank()) {
                sb.append("(No fatal crashes recorded — clean run!)\n")
            } else {
                sb.append(crashText).append('\n')
            }
        } else {
            appendScorecardAndIssues(appCtx, sb, snapshot, includeCrashCount = true)
            sb.append("\n--- ").append(channel.label).append(" Timeline (").append(snapshot.size).append(" events) ---\n")
            if (snapshot.isEmpty()) {
                sb.append("(No events recorded in this module yet)\n")
            } else {
                val linesText = snapshot.joinToString("\n")
                sb.append(linesText).append('\n')
            }
        }

        val logcatSnippet = captureOwnProcessLogcat(
            maxLines = if (forFileExport) 150 else 50,
            maxChars = if (forFileExport) 24_000 else 5_500
        )
        if (logcatSnippet.isNotBlank()) {
            sb.append("\n--- Filtered System Logcat (warnings, errors & BeatWall) ---\n")
            sb.append(logcatSnippet).append('\n')
        }

        val raw = scrubSecrets(sb.toString())
        return if (forFileExport) raw else trimCompleteLinesTail(raw, MAX_COPY_CHARS)
    }

    fun buildFullBundleReport(context: Context): String {
        val appCtx = context.applicationContext
        val sb = StringBuilder(32_768)
        appendCommonHeader(appCtx, sb, "FULL BLACK-BOX BUNDLE")
        val brainLines = readChannelSnapshot(appCtx, DiagChannel.BRAIN)
        val driveLines = readChannelSnapshot(appCtx, DiagChannel.DRIVE)
        // Avoid double-counting car/AA [ROLL] entries written to both BRAIN and DRIVE
        val scoreLines = brainLines + driveLines.filterNot { it.contains("[ROLL]") }
        appendScorecardAndIssues(appCtx, sb, scoreLines, includeCrashCount = true)

        for (ch in DiagChannel.values()) {
            sb.append("\n========================================\n")
            sb.append("MODULE: ").append(ch.label).append('\n')
            appendChannelStatusLine(appCtx, sb, ch)
            if (ch == DiagChannel.CRASHES) {
                val crashText = readCrashHistory(appCtx)
                if (crashText.isBlank()) {
                    sb.append("(No fatal crashes recorded — clean run!)\n")
                } else {
                    sb.append(crashText).append('\n')
                }
            } else {
                val lines = readChannelSnapshot(appCtx, ch)
                sb.append("Events: ").append(lines.size).append('\n')
                if (lines.isEmpty()) {
                    sb.append("(No events recorded in this module yet)\n")
                } else {
                    for (line in lines) sb.append(line).append('\n')
                }
            }
        }

        val logcatSnippet = captureOwnProcessLogcat(maxLines = 180, maxChars = 28_000)
        sb.append("\n========================================\n")
        sb.append("FILTERED SYSTEM LOGCAT (warnings, errors & BeatWall)\n")
        if (logcatSnippet.isBlank()) {
            sb.append("(Clean — no warnings or errors in own-process logcat)\n")
        } else {
            sb.append(logcatSnippet).append('\n')
        }
        return scrubSecrets(sb.toString())
    }

    fun exportReportToTempFile(context: Context, channel: DiagChannel? = null): File? {
        val appCtx = context.applicationContext
        return try {
            cleanupOldExports(appCtx)
            val dir = File(appCtx.cacheDir, EXPORT_DIR_NAME)
            if (!dir.exists()) dir.mkdirs()
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val tag = channel?.name?.lowercase(Locale.US) ?: "full"
            val file = File(dir, "BeatWall_BlackBox_${tag}_$ts.txt")
            val content = if (channel == null) {
                buildFullBundleReport(appCtx)
            } else {
                buildShareableReport(appCtx, channel, forFileExport = true)
            }
            file.writeText(content, Charsets.UTF_8)
            file
        } catch (_: Throwable) {
            null
        }
    }

    fun saveReportToDownloads(context: Context, channel: DiagChannel? = null): String? {
        val appCtx = context.applicationContext
        val resolver = appCtx.contentResolver
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val tag = channel?.name?.lowercase(Locale.US) ?: "full"
        val displayName = "BeatWall_BlackBox_${tag}_$ts.txt"
        val content = if (channel == null) {
            buildFullBundleReport(appCtx)
        } else {
            buildShareableReport(appCtx, channel, forFileExport = true)
        }

        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/BeatWall"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, relPath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (_: Throwable) {
            null
        } ?: return null

        return try {
            val out = resolver.openOutputStream(uri)
            if (out == null) {
                try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
                return null
            }
            out.use { stream ->
                stream.write(content.toByteArray(Charsets.UTF_8))
                stream.flush()
            }
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            pruneOldDownloads(appCtx, maxKeep = 5)
            displayName
        } catch (_: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
            null
        }
    }

    private fun pruneOldDownloads(appCtx: Context, maxKeep: Int = 5) {
        try {
            val resolver = appCtx.contentResolver
            val projection = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME)
            val selection = "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?"
            val args = arrayOf("BeatWall_BlackBox_%.txt")
            val sortOrder = "${MediaStore.Downloads.DATE_ADDED} DESC"
            val ids = ArrayList<Long>()
            resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, sortOrder)?.use { c ->
                val idCol = c.getColumnIndex(MediaStore.Downloads._ID)
                if (idCol >= 0) {
                    while (c.moveToNext()) {
                        ids.add(c.getLong(idCol))
                    }
                }
            }
            if (ids.size > maxKeep) {
                for (i in maxKeep until ids.size) {
                    val delUri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ids[i])
                    try { resolver.delete(delUri, null, null) } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun cleanupOldExports(appCtx: Context) {
        try {
            val dir = File(appCtx.cacheDir, EXPORT_DIR_NAME)
            if (!dir.exists()) return
            val cutoff = System.currentTimeMillis() - EXPORT_MAX_AGE_MS
            dir.listFiles()?.forEach { f ->
                if (f.lastModified() < cutoff) f.delete()
            }
        } catch (_: Throwable) {
        }
    }

    private fun readChannelSnapshot(appCtx: Context, channel: DiagChannel): List<String> =
        synchronized(lock) {
            val st = channels[channel] ?: ChannelState()
            if (!st.loadedFromDisk) loadFromDiskLocked(appCtx, channel, st)
            st.ring.toList()
        }

    private fun readCrashHistory(appCtx: Context): String = try {
        val f = File(appCtx.filesDir, DiagChannel.CRASHES.fileName)
        if (f.exists()) f.readText().trim() else ""
    } catch (_: Throwable) {
        ""
    }

    private fun appendCommonHeader(appCtx: Context, sb: StringBuilder, title: String) {
        val pkgInfo = try {
            appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
        } catch (_: Throwable) {
            null
        }
        val verName = pkgInfo?.versionName ?: "?"
        val verCode = try { pkgInfo?.longVersionCode ?: 0L } catch (_: Throwable) { 0L }
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val screenOn = try { pm?.isInteractive == true } catch (_: Throwable) { true }
        val battUnrestricted = try { pm?.isIgnoringBatteryOptimizations(appCtx.packageName) == true } catch (_: Throwable) { false }
        val thermal = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) pm?.currentThermalStatus ?: -1 else -1
        } catch (_: Throwable) {
            -1
        }
        val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val battPct = try {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        } catch (_: Throwable) {
            -1
        }
        val btDev = getConnectedBluetoothAudioDeviceName(appCtx)

        sb.append("=== BeatWall Black-Box [").append(title).append("] ===\n")
        sb.append("App: v").append(verName).append(" (").append(verCode).append(")")
            .append(" · ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            .append(" · Android ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("Now: ").append(timeFmt.get()?.format(Date()) ?: "")
            .append(" · screenOn=").append(screenOn)
            .append(" · bt=").append(btDev)
            .append(" · batt=").append(battPct).append("%")
            .append(" · battUnrestricted=").append(battUnrestricted)
            .append(" · thermal=").append(thermal).append("\n")
    }

    private fun appendChannelStatusLine(appCtx: Context, sb: StringBuilder, channel: DiagChannel) {
        val live = try {
            MediaSessionTracker.getInstance(appCtx).getCurrentState()
        } catch (_: Throwable) {
            null
        }
        when (channel) {
            DiagChannel.DRIVE -> {
                val ui = appCtx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
                val carUi = try {
                    ui?.currentModeType == Configuration.UI_MODE_TYPE_CAR
                } catch (_: Throwable) {
                    false
                }
                val curSlot = MoodDialMatrix.detectMicroSlot(appCtx)
                val activeMood = MoodPreset.fromId(SpotifyPrefsStore.getActiveMoodId(appCtx))
                sb.append("Drive: slot=").append(curSlot.name).append(" (").append(curSlot.shortLabel).append(")")
                    .append(" · mood=").append(activeMood.label)
                    .append(" · aaConnected=").append(BeatWallAutoMediaService.isAndroidAutoConnectedNow)
                    .append(" · carUi=").append(carUi)
                    .append(" · route=").append(SpotifyPrefsStore.getRecentAudioRouteContext(appCtx))
                    .append(" · playing=").append(live?.isPlaying == true)
                    .append(" · title='").append(live?.title?.take(48) ?: "(none)").append("'\n")
            }
            DiagChannel.LYRICS -> {
                val synced = live?.lyrics?.any { it.timeMs > 0L } == true
                val posMs = try { live?.currentPositionMs() ?: 0L } catch (_: Throwable) { 0L }
                val nlsEnabled = try { MediaListenerService.isEnabled(appCtx) } catch (_: Throwable) { false }
                sb.append("Track: title='").append(live?.title?.take(60) ?: "(none)")
                    .append("' · artist='").append(live?.artist?.take(40) ?: "")
                    .append("' · pkg=").append(live?.packageName ?: "(none)")
                    .append(" · playing=").append(live?.isPlaying == true)
                    .append(" · pos=").append(posMs).append("/").append(live?.durationMs ?: 0L).append("ms")
                    .append(" · lines=").append(live?.lyrics?.size ?: 0)
                    .append(" · synced=").append(synced)
                    .append(" · fetching=").append(live?.isFetchingLyrics == true)
                    .append(" · nlsEnabled=").append(nlsEnabled)
                    .append(" · nlsBound=").append(MediaListenerService.isBoundNow).append("\n")
            }
            DiagChannel.WALLPAPER -> {
                val cfg = try { AuraPreferences.load(appCtx) } catch (_: Throwable) { null }
                val loc = try { LocationStore.load(appCtx) } catch (_: Throwable) { null }
                val sky = try {
                    if (loc != null) WeatherClient.getCachedOrRefresh(appCtx, loc.lat, loc.lon).sky.name else "UNKNOWN"
                } catch (_: Throwable) {
                    "UNKNOWN"
                }
                sb.append("Wallpaper: mode=").append(cfg?.mode?.name ?: "?")
                    .append(" · sky=").append(sky)
                    .append(" · city=").append(loc?.cityName ?: "?")
                    .append(" · vis=").append(BeatWallHealthSnapshot.isWallpaperVisible)
                    .append(" · loopRunning=").append(BeatWallHealthSnapshot.isLoopRunning)
                    .append(" · hz=").append(BeatWallHealthSnapshot.requestedHz.toInt())
                    .append(" · visAudio=").append(BeatWallHealthSnapshot.isVisualizerActive)
                    .append(" · thermalThrottled=").append(BeatWallHealthSnapshot.isThermalThrottled)
                    .append(" · tier=").append(BeatWallHealthSnapshot.thermalTierLabel)
                    .append(" · aaConnected=").append(BeatWallAutoMediaService.isAndroidAutoConnectedNow).append("\n")
            }
            DiagChannel.BRAIN -> {
                val curSlot = MoodDialMatrix.detectMicroSlot(appCtx)
                val activeMood = MoodPreset.fromId(SpotifyPrefsStore.getActiveMoodId(appCtx))
                val online = try { SpotifyMoodEngine.hasValidatedInternet(appCtx) } catch (_: Throwable) { false }
                sb.append("Brain: mood=").append(activeMood.label)
                    .append(" · slot=").append(curSlot.name)
                    .append(" · connected=").append(SpotifyPrefsStore.isConnected(appCtx))
                    .append(" · online=").append(online)
                    .append(" · quota429=").append(SpotifyMoodEngine.isQuotaExceededCooldown(appCtx))
                    .append(" · netChoked=").append(SpotifyMoodEngine.isNetworkChoked())
                    .append(" · lastDNA=").append(SpotifyPrefsStore.getLastDnaLabel(appCtx).ifBlank { "(none)" }).append("\n")
            }
            DiagChannel.CRASHES -> {
                sb.append("CrashGuard: active=").append(crashHandlerInstalled.get()).append("\n")
            }
        }
    }

    private fun appendScorecardAndIssues(
        appCtx: Context,
        sb: StringBuilder,
        lines: List<String>,
        includeCrashCount: Boolean
    ) {
        var rollOk = 0
        var rollFail = 0
        var rollDtSum = 0L
        var rollDtCount = 0
        var instantHits = 0
        var aiGemini = 0
        var aiGroq = 0
        var aiLocal = 0
        var aiErr = 0
        var aaResumes = 0

        val issues = ArrayList<String>(12)
        for (l in lines) {
            if (l.contains("[ROLL]")) {
                if (l.contains("ok=true")) rollOk++ else if (l.contains("ok=false")) rollFail++
                if (l.contains("instant tracks")) instantHits++
                val m = rollDtRegex.find(l)
                val ms = m?.groupValues?.getOrNull(1)?.toLongOrNull()
                if (ms != null && ms in 1L..120_000L) {
                    rollDtSum += ms
                    rollDtCount++
                }
            }
            if (l.contains("[AI_MOOD_PLAN]") || l.contains("[AI_CURATE]") || l.contains("[AI_PLAN]")) {
                when {
                    l.contains("tier=gemini", ignoreCase = true) -> aiGemini++
                    l.contains("tier=groq", ignoreCase = true) -> aiGroq++
                    l.contains("tier=local", ignoreCase = true) || l.contains("tier=skip", ignoreCase = true) -> aiLocal++
                }
            }
            if (l.contains("[AI_ERR]")) aiErr++
            if (l.contains("Auto-resumed after Gemini/Voice")) aaResumes++

            if (issueKeywords.any { l.contains(it) }) {
                issues.add(l)
            }
        }

        val avgMsStr = if (rollDtCount > 0) "${rollDtSum / rollDtCount}ms" else "-"
        val crashCount = if (includeCrashCount) {
            val ct = readCrashHistory(appCtx)
            if (ct.isBlank()) 0 else ct.split("=== CRASH ").size - 1
        } else 0

        sb.append("Scorecard: Rolls=").append(rollOk).append("ok/").append(rollFail).append("fail")
            .append(" (avg ").append(avgMsStr).append(", instant=").append(instantHits).append(")")
            .append(" · AI=Gemini:").append(aiGemini).append("/Groq:").append(aiGroq).append("/Local:").append(aiLocal).append("/Err:").append(aiErr)
            .append(" · AA_Resumes=").append(aaResumes)
            .append(" · Crashes=").append(crashCount).append("\n")

        if (issues.isNotEmpty()) {
            val recentIssues = issues.takeLast(8)
            sb.append("\n--- Key Issues & Marks (").append(recentIssues.size).append(") ---\n")
            for (il in recentIssues) sb.append(il).append('\n')
        }
    }

    private fun trimCompleteLinesTail(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val cut = text.length - maxChars
        val nl = text.indexOf('\n', cut)
        val header = "[... older lines trimmed for chat copy — use Share Full .txt for complete log ...]\n"
        return if (nl in cut until text.length) {
            header + text.substring(nl + 1)
        } else {
            text.takeLast(maxChars)
        }
    }

    private fun getConnectedBluetoothAudioDeviceName(appCtx: Context): String {
        return try {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return "none"
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val bt = outputs.firstOrNull { d ->
                d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    d.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            } ?: return "none"
            bt.productName?.toString()?.trim()?.ifBlank { "BT-Audio" } ?: "BT-Audio"
        } catch (_: Throwable) {
            "none"
        }
    }

    private fun loadFromDiskLocked(appCtx: Context, channel: DiagChannel, st: ChannelState) {
        st.loadedFromDisk = true
        try {
            val file = File(appCtx.filesDir, channel.fileName)
            if (!file.exists()) return
            val lines = file.readLines()
            val tail = if (lines.size > MAX_EVENTS_PER_CHANNEL) lines.takeLast(MAX_EVENTS_PER_CHANNEL) else lines
            for (l in tail) {
                if (l.isNotBlank()) st.ring.addLast(l)
            }
        } catch (_: Throwable) {
        }
    }

    private fun scheduleFlush(appCtx: Context, channel: DiagChannel) {
        ioExec.execute {
            val copy: List<String> = synchronized(lock) {
                val st = channels[channel] ?: return@execute
                if (!st.dirty) return@execute
                st.dirty = false
                st.ring.toList()
            }
            try {
                val file = File(appCtx.filesDir, channel.fileName)
                file.writeText(copy.joinToString("\n"))
            } catch (_: Throwable) {
            }
        }
    }

    private fun isUsefulLogcatLine(line: String): Boolean {
        if (line.isBlank()) return false
        if (noisyLogcatMarkers.any { line.contains(it) }) return false
        if (line.contains(" W/") || line.contains(" E/") || line.contains(" F/")) return true
        return signalLogcatMarkers.any { line.contains(it) }
    }

    private fun captureOwnProcessLogcat(maxLines: Int = 50, maxChars: Int = 5_500): String {
        var proc: java.lang.Process? = null
        var killerRef: Thread? = null
        return try {
            val pid = Process.myPid().toString()
            proc = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "300", "--pid=$pid")
                .redirectErrorStream(true)
                .start()
            val pRef = proc
            val killer = Thread({
                try {
                    Thread.sleep(2000L)
                    if (pRef.isAlive) pRef.destroyForcibly()
                } catch (_: Throwable) {
                }
            }, "BeatWall-LogcatGuard").apply { isDaemon = true }
            killerRef = killer
            killer.start()

            // Always read to the END (newest lines) into a rolling line ring so the tail is never lost!
            val kept = ArrayDeque<String>(maxLines + 4)
            pRef.inputStream.bufferedReader().useLines { seq ->
                for (rawLine in seq) {
                    val clean = sanitize(rawLine)
                    if (!isUsefulLogcatLine(clean)) continue
                    if (kept.size >= maxLines) kept.removeFirst()
                    kept.addLast(clean.take(400))
                }
            }
            pRef.waitFor(300L, TimeUnit.MILLISECONDS)

            // Trim from the front on complete line boundaries only
            var totalChars = 0
            val finalLines = ArrayDeque<String>(kept.size)
            for (l in kept.asReversed()) {
                val addLen = l.length + 1
                if (totalChars + addLen > maxChars && finalLines.isNotEmpty()) break
                finalLines.addFirst(l)
                totalChars += addLen
            }
            finalLines.joinToString("\n")
        } catch (_: Throwable) {
            ""
        } finally {
            try {
                killerRef?.interrupt()
            } catch (_: Throwable) {
            }
            try {
                proc?.destroyForcibly()
            } catch (_: Throwable) {
            }
        }
    }
}
