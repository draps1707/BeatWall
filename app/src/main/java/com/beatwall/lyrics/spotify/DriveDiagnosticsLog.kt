package com.beatwall.lyrics.spotify

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * BeatWall v31.1.4 — Phone-Only Drive Black-Box Flight Recorder.
 *
 * Captures millisecond-timestamped Android Auto, AudioBeatReactor, MediaSession,
 * Gemini/Voice resume, and Spotify roll events in a tiny rolling ring-buffer
 * (< 35 KB, survives app restarts) so drives can be diagnosed 100% from the phone
 * with zero PC or ADB required.
 */
object DriveDiagnosticsLog {

    private const val LOG_FILE_NAME = "drive_blackbox.log"
    private const val MAX_EVENTS = 300
    private val lock = Any()
    private val ring = ArrayDeque<String>(MAX_EVENTS + 16)
    @Volatile private var loadedFromDisk = false
    @Volatile private var dirty = false
    @Volatile private var lastFlushMs = 0L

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

    private val bearerScrubRegex = Regex("""Bearer\s+[A-Za-z0-9._\-~+/]+=*""", RegexOption.IGNORE_CASE)

    fun record(context: Context?, tag: String, detail: String, flushNow: Boolean = false) {
        val appCtx = context?.applicationContext
        val ts = timeFmt.get()?.format(Date()) ?: ""
        val safeDetail = detail
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(bearerScrubRegex, "Bearer [REDACTED]")
            .take(220)
        val line = "$ts [$tag] $safeDetail"
        var shouldFlush = false
        synchronized(lock) {
            if (!loadedFromDisk && appCtx != null) {
                loadFromDiskLocked(appCtx)
            }
            if (ring.size >= MAX_EVENTS) {
                ring.removeFirst()
            }
            ring.addLast(line)
            dirty = true
            val now = System.currentTimeMillis()
            if (appCtx != null && (flushNow || now - lastFlushMs >= 4_000L)) {
                lastFlushMs = now
                shouldFlush = true
            }
        }
        if (shouldFlush && appCtx != null) {
            scheduleFlush(appCtx)
        }
    }

    fun clear(context: Context) {
        val appCtx = context.applicationContext
        synchronized(lock) {
            ring.clear()
            loadedFromDisk = true
            dirty = false
        }
        ioExec.execute {
            try {
                File(appCtx.filesDir, LOG_FILE_NAME).delete()
            } catch (_: Throwable) {
            }
        }
    }

    fun buildShareableReport(context: Context): String {
        val appCtx = context.applicationContext
        val snapshot: List<String> = synchronized(lock) {
            if (!loadedFromDisk) loadFromDiskLocked(appCtx)
            ring.toList()
        }
        val sb = StringBuilder(8192)
        val pkgInfo = try {
            appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
        } catch (_: Throwable) {
            null
        }
        val verName = pkgInfo?.versionName ?: "31.1.5"
        val verCode = try {
            pkgInfo?.longVersionCode ?: 227L
        } catch (_: Throwable) {
            227L
        }
        val ui = appCtx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val carMode = try {
            ui?.currentModeType == Configuration.UI_MODE_TYPE_CAR
        } catch (_: Throwable) {
            false
        }
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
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
        val curSlot = MoodDialMatrix.detectMicroSlot(appCtx)
        val activeMood = MoodPreset.fromId(SpotifyPrefsStore.getActiveMoodId(appCtx))
        val route = SpotifyPrefsStore.getRecentAudioRouteContext(appCtx)

        sb.append("=== BeatWall Drive Black-Box ===\n")
        sb.append("App: v").append(verName).append(" (").append(verCode).append(")\n")
        sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            .append(" · Android ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("Now: ").append(timeFmt.get()?.format(Date()) ?: "")
            .append(" · Slot=").append(curSlot.name).append(" (").append(curSlot.shortLabel).append(")\n")
        sb.append("State: mood=").append(activeMood.label)
            .append(" · route=").append(route)
            .append(" · carUiMode=").append(carMode)
            .append(" · batt=").append(battPct).append("%")
            .append(" · thermal=").append(thermal).append("\n")
        sb.append("LastDNA: ").append(SpotifyPrefsStore.getLastDnaLabel(appCtx).ifBlank { "(none)" }).append("\n")
        sb.append("\n--- Drive Timeline (").append(snapshot.size).append(" events) ---\n")
        if (snapshot.isEmpty()) {
            sb.append("(No events recorded yet — connect to car or play a track first)\n")
        } else {
            for (line in snapshot) {
                sb.append(line).append('\n')
            }
        }

        val logcatSnippet = captureOwnProcessLogcat()
        if (logcatSnippet.isNotBlank()) {
            sb.append("\n--- Own-Process System Logcat (last 120 lines) ---\n")
            sb.append(logcatSnippet)
        }
        return sb.toString()
    }

    private fun loadFromDiskLocked(appCtx: Context) {
        loadedFromDisk = true
        try {
            val file = File(appCtx.filesDir, LOG_FILE_NAME)
            if (!file.exists()) return
            val lines = file.readLines()
            val tail = if (lines.size > MAX_EVENTS) lines.takeLast(MAX_EVENTS) else lines
            for (l in tail) {
                if (l.isNotBlank()) ring.addLast(l)
            }
        } catch (_: Throwable) {
        }
    }

    private fun scheduleFlush(appCtx: Context) {
        ioExec.execute {
            val copy: List<String> = synchronized(lock) {
                if (!dirty) return@execute
                dirty = false
                ring.toList()
            }
            try {
                val file = File(appCtx.filesDir, LOG_FILE_NAME)
                file.writeText(copy.joinToString("\n"))
            } catch (_: Throwable) {
            }
        }
    }

    private fun captureOwnProcessLogcat(): String {
        var proc: java.lang.Process? = null
        return try {
            val pid = Process.myPid().toString()
            proc = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "100", "--pid=$pid")
                .redirectErrorStream(true)
                .start()
            val pRef = proc
            // Guard against pipe stall: kill process if drain exceeds 1500ms
            val killer = Thread({
                try {
                    Thread.sleep(1500L)
                    if (pRef.isAlive) pRef.destroyForcibly()
                } catch (_: Throwable) {
                }
            }, "BeatWall-LogcatGuard").apply { isDaemon = true }
            killer.start()
            val sb = StringBuilder(4096)
            val buf = CharArray(2048)
            pRef.inputStream.bufferedReader().use { reader ->
                var total = 0
                while (total < 16_384) {
                    val n = reader.read(buf)
                    if (n <= 0) break
                    val take = minOf(n, 16_384 - total)
                    sb.append(buf, 0, take)
                    total += take
                }
            }
            pRef.waitFor(300L, TimeUnit.MILLISECONDS)
            sb.toString().replace(bearerScrubRegex, "Bearer [REDACTED]").takeLast(14_000)
        } catch (_: Throwable) {
            ""
        } finally {
            try {
                proc?.destroyForcibly()
            } catch (_: Throwable) {
            }
        }
    }
}
