package com.beatwall.lyrics.spotify

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import com.beatwall.lyrics.AuraPreferences
import com.beatwall.lyrics.LocationStore
import com.beatwall.lyrics.MediaSessionTracker
import com.beatwall.lyrics.WeatherClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.EnumMap
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class DiagChannel(val label: String, val fileName: String) {
    DRIVE("Drive & Android Auto", "diag_drive.log"),
    LYRICS("Lyrics & Sync", "diag_lyrics.log"),
    WALLPAPER("Wallpaper & Biomes", "diag_wallpaper.log"),
    BRAIN("Spotify & Music Brain", "diag_brain.log")
}

/**
 * BeatWall v31.1.7 — 4-Channel Modular Diagnostics Black-Box.
 *
 * Isolates Drive/AA, Lyrics/Sync, Wallpaper/Biomes, and Spotify/Music Brain into 4 tiny
 * ring-buffers (120 events / ~12 KB each, async disk persistence on a MIN_PRIORITY thread)
 * so you can copy ONLY the relevant module to Gemini with zero noise and zero 120 FPS impact.
 */
object DriveDiagnosticsLog {

    private const val MAX_EVENTS_PER_CHANNEL = 120
    private val lock = Any()

    private class ChannelState {
        val ring = ArrayDeque<String>(MAX_EVENTS_PER_CHANNEL + 8)
        var loadedFromDisk = false
        var dirty = false
        var lastFlushMs = 0L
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

    private val bearerScrubRegex = Regex("""Bearer\s+[A-Za-z0-9._\-~+/]+=*""", RegexOption.IGNORE_CASE)

    fun record(
        context: Context?,
        tag: String,
        detail: String,
        flushNow: Boolean = false,
        channel: DiagChannel = DiagChannel.DRIVE
    ) {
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
            val st = channels[channel] ?: return
            if (!st.loadedFromDisk && appCtx != null) {
                loadFromDiskLocked(appCtx, channel, st)
            }
            if (st.ring.size >= MAX_EVENTS_PER_CHANNEL) {
                st.ring.removeFirst()
            }
            st.ring.addLast(line)
            st.dirty = true
            val now = System.currentTimeMillis()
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
            }
        }
        ioExec.execute {
            for (ch in targets) {
                try {
                    File(appCtx.filesDir, ch.fileName).delete()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun buildShareableReport(context: Context, channel: DiagChannel = DiagChannel.DRIVE): String {
        val appCtx = context.applicationContext
        val snapshot: List<String> = synchronized(lock) {
            val st = channels[channel] ?: ChannelState()
            if (!st.loadedFromDisk) loadFromDiskLocked(appCtx, channel, st)
            st.ring.toList()
        }
        val sb = StringBuilder(6144)
        val pkgInfo = try {
            appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
        } catch (_: Throwable) {
            null
        }
        val verName = pkgInfo?.versionName ?: "31.1.7"
        val verCode = try {
            pkgInfo?.longVersionCode ?: 229L
        } catch (_: Throwable) {
            229L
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

        sb.append("=== BeatWall Black-Box [").append(channel.label).append("] ===\n")
        sb.append("App: v").append(verName).append(" (").append(verCode).append(")")
            .append(" · ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            .append(" · Android ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("Now: ").append(timeFmt.get()?.format(Date()) ?: "")
            .append(" · batt=").append(battPct).append("%")
            .append(" · thermal=").append(thermal).append("\n")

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
                    .append(" · route=").append(SpotifyPrefsStore.getRecentAudioRouteContext(appCtx)).append("\n")
            }
            DiagChannel.LYRICS -> {
                val live = try {
                    MediaSessionTracker.getInstance(appCtx).getCurrentState()
                } catch (_: Throwable) {
                    null
                }
                sb.append("Track: title='").append(live?.title?.take(42) ?: "(none)")
                    .append("' · artist='").append(live?.artist?.take(32) ?: "")
                    .append("' · playing=").append(live?.isPlaying == true)
                    .append(" · lines=").append(live?.lyrics?.size ?: 0)
                    .append(" · fetching=").append(live?.isFetchingLyrics == true).append("\n")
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
                    .append(" · aaConnected=").append(BeatWallAutoMediaService.isAndroidAutoConnectedNow).append("\n")
            }
            DiagChannel.BRAIN -> {
                val curSlot = MoodDialMatrix.detectMicroSlot(appCtx)
                val activeMood = MoodPreset.fromId(SpotifyPrefsStore.getActiveMoodId(appCtx))
                sb.append("Brain: mood=").append(activeMood.label)
                    .append(" · slot=").append(curSlot.name)
                    .append(" · connected=").append(SpotifyPrefsStore.isConnected(appCtx))
                    .append(" · lastDNA=").append(SpotifyPrefsStore.getLastDnaLabel(appCtx).ifBlank { "(none)" }).append("\n")
            }
        }

        sb.append("\n--- ").append(channel.label).append(" Timeline (").append(snapshot.size).append(" events) ---\n")
        if (snapshot.isEmpty()) {
            sb.append("(No events recorded in this module yet)\n")
        } else {
            for (line in snapshot) {
                sb.append(line).append('\n')
            }
        }

        val logcatSnippet = captureOwnProcessLogcat()
        if (logcatSnippet.isNotBlank()) {
            sb.append("\n--- Own-Process System Logcat (last 80 lines) ---\n")
            sb.append(logcatSnippet)
        }
        return sb.toString()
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

    private fun captureOwnProcessLogcat(): String {
        var proc: java.lang.Process? = null
        return try {
            val pid = Process.myPid().toString()
            proc = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "80", "--pid=$pid")
                .redirectErrorStream(true)
                .start()
            val pRef = proc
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
                while (total < 12_288) {
                    val n = reader.read(buf)
                    if (n <= 0) break
                    val take = minOf(n, 12_288 - total)
                    sb.append(buf, 0, take)
                    total += take
                }
            }
            pRef.waitFor(300L, TimeUnit.MILLISECONDS)
            sb.toString().replace(bearerScrubRegex, "Bearer [REDACTED]").takeLast(10_000)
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
