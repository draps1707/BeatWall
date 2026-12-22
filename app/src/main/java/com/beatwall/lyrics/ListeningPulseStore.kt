package com.beatwall.lyrics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.ColorUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

data class SavedLyricLine(
    val line: String,
    val title: String,
    val artist: String,
    val accentColor: Int,
    val savedAtMs: Long
)

data class WeeklyPulseSummary(
    val trackCount: Int,
    val totalMinutes: Int,
    val spotifyCount: Int,
    val ytMusicCount: Int,
    val notebookLmCount: Int,
    val classicalCount: Int,
    val topArtist: String,
    val topTrack: String
)

/**
 * BeatWall v21.0 — 100% Offline Private Listening Pulse & Lyric Card Store
 *
 * - Keeps a tiny 7-day rolling listening log in SharedPreferences (< 8 KB, zero cloud/network).
 * - Stores up to 40 Saved Lyric Lines and generates 1080x1350 aesthetic aura PNG lyric cards.
 */
object ListeningPulseStore {

    private const val PREFS_NAME = "beatwall_pulse_store"
    private const val KEY_EVENTS = "pulse_events_v1"
    private const val KEY_SAVED_LYRICS = "saved_lyrics_v1"
    private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_EVENTS = 220
    private const val MAX_SAVED_LYRICS = 40

    @Volatile private var lastLoggedKey: String = ""
    @Volatile private var lastLoggedAtMs: Long = 0L

    private val storeLock = Any()
    private var cachedEventsJson: JSONArray? = null
    private var cachedSavedLyrics: List<SavedLyricLine>? = null

    private fun loadEventsLocked(context: Context): JSONArray {
        cachedEventsJson?.let { return it }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(prefs.getString(KEY_EVENTS, "[]") ?: "[]")
        } catch (_: Throwable) {
            JSONArray()
        }
        cachedEventsJson = arr
        return arr
    }

    private fun loadSavedLyricsLocked(context: Context): List<SavedLyricLine> {
        cachedSavedLyrics?.let { return it }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(prefs.getString(KEY_SAVED_LYRICS, "[]") ?: "[]")
        } catch (_: Throwable) {
            JSONArray()
        }
        val list = ArrayList<SavedLyricLine>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(
                SavedLyricLine(
                    line = obj.optString("l", ""),
                    title = obj.optString("t", ""),
                    artist = obj.optString("a", ""),
                    accentColor = obj.optInt("c", 0xFF7DD3FC.toInt()),
                    savedAtMs = obj.optLong("ts", 0L)
                )
            )
        }
        cachedSavedLyrics = list
        return list
    }

    fun recordTrackPlay(
        context: Context,
        title: String,
        artist: String,
        packageName: String,
        durationMs: Long,
        isNotebookLm: Boolean
    ) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return
        val cleanArtist = artist.trim()
        val now = System.currentTimeMillis()
        val key = "${cleanTitle.lowercase(Locale.US)}|${cleanArtist.lowercase(Locale.US)}|$packageName"
        val mood = ClassicalMoodDetector.detect(cleanTitle, cleanArtist)
        val isClassical = mood.style != InstrumentalStyle.GENERAL
        val estMin = ((durationMs.coerceIn(60_000L, 45L * 60_000L)) / 60_000L).toInt().coerceAtLeast(1)

        synchronized(storeLock) {
            // Dedupe repeated updates for the same active track within 3 minutes
            if (key == lastLoggedKey && (now - lastLoggedAtMs) < 180_000L) return
            lastLoggedKey = key
            lastLoggedAtMs = now

            val arr = loadEventsLocked(context)
            val pruned = JSONArray()
            val cutoff = now - SEVEN_DAYS_MS
            val startIdx = (arr.length() - (MAX_EVENTS - 1)).coerceAtLeast(0)
            for (i in startIdx until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optLong("ts", 0L) >= cutoff) {
                    pruned.put(obj)
                }
            }
            pruned.put(JSONObject().apply {
                put("t", cleanTitle.take(80))
                put("a", cleanArtist.take(60))
                put("p", packageName)
                put("m", estMin)
                put("nb", isNotebookLm)
                put("cl", isClassical)
                put("ts", now)
            })
            cachedEventsJson = pruned
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_EVENTS, pruned.toString()).apply()
        }
    }

    fun getWeeklySummary(context: Context): WeeklyPulseSummary {
        val cutoff = System.currentTimeMillis() - SEVEN_DAYS_MS
        var count = 0
        var totalMin = 0
        var spotify = 0
        var ytMusic = 0
        var notebook = 0
        var classical = 0
        val artistCounts = HashMap<String, Int>()
        val trackCounts = HashMap<String, Int>()

        synchronized(storeLock) {
            val arr = loadEventsLocked(context)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optLong("ts", 0L) < cutoff) continue
                count++
                totalMin += obj.optInt("m", 3).coerceIn(1, 45)
                val pkg = obj.optString("p", "")
                when {
                    obj.optBoolean("nb", false) -> notebook++
                    pkg.contains("spotify", true) -> spotify++
                    pkg.contains("youtube.music", true) -> ytMusic++
                }
                if (obj.optBoolean("cl", false)) classical++
                val a = obj.optString("a", "").trim()
                if (a.isNotEmpty()) artistCounts[a] = (artistCounts[a] ?: 0) + 1
                val t = obj.optString("t", "").trim()
                if (t.isNotEmpty()) trackCounts[t] = (trackCounts[t] ?: 0) + 1
            }
        }

        val topArtist = artistCounts.maxByOrNull { it.value }?.key ?: "—"
        val topTrack = trackCounts.maxByOrNull { it.value }?.key ?: "—"
        return WeeklyPulseSummary(
            trackCount = count,
            totalMinutes = totalMin,
            spotifyCount = spotify,
            ytMusicCount = ytMusic,
            notebookLmCount = notebook,
            classicalCount = classical,
            topArtist = topArtist,
            topTrack = topTrack
        )
    }

    fun saveLyricLine(
        context: Context,
        line: String,
        title: String,
        artist: String,
        accentColor: Int
    ): Boolean {
        val cleanLine = line.trim()
        if (cleanLine.isEmpty()) return false
        val cleanTitle = title.trim().take(80)
        val cleanArtist = artist.trim().take(60)
        val now = System.currentTimeMillis()
        synchronized(storeLock) {
            val existing = loadSavedLyricsLocked(context)
            val updated = ArrayList<SavedLyricLine>(MAX_SAVED_LYRICS)
            updated.add(
                SavedLyricLine(
                    line = cleanLine.take(200),
                    title = cleanTitle,
                    artist = cleanArtist,
                    accentColor = accentColor,
                    savedAtMs = now
                )
            )
            for (item in existing) {
                if (updated.size >= MAX_SAVED_LYRICS) break
                if (item.line.equals(cleanLine, ignoreCase = true) &&
                    item.title.equals(title.trim(), ignoreCase = true)
                ) continue
                updated.add(item)
            }
            cachedSavedLyrics = updated
            val out = JSONArray()
            for (item in updated) {
                out.put(JSONObject().apply {
                    put("l", item.line)
                    put("t", item.title)
                    put("a", item.artist)
                    put("c", item.accentColor)
                    put("ts", item.savedAtMs)
                })
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_SAVED_LYRICS, out.toString()).apply()
        }
        return true
    }

    fun getSavedLyrics(context: Context): List<SavedLyricLine> {
        return synchronized(storeLock) { loadSavedLyricsLocked(context).toList() }
    }

    /** Renders a crisp 1080x1350 aesthetic blurred-aura lyric card PNG into cacheDir for sharing. */
    fun renderLyricCardPng(
        context: Context,
        line: String,
        title: String,
        artist: String,
        accentColor: Int
    ): File {
        val w = 1080
        val h = 1350
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val deepBg = ColorUtils.blendARGB(0xFF070912.toInt(), accentColor, 0.22f)
        val midBg = ColorUtils.blendARGB(0xFF0D111C.toInt(), accentColor, 0.36f)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                intArrayOf(deepBg, midBg, 0xFF05070D.toInt()),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        // Two soft atmospheric aura orbs
        val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val glow1 = ColorUtils.setAlphaComponent(accentColor, 95)
        orbPaint.shader = RadialGradient(
            w * 0.24f, h * 0.26f, w * 0.62f,
            intArrayOf(glow1, Color.TRANSPARENT), null, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w * 0.24f, h * 0.26f, w * 0.62f, orbPaint)

        val glow2 = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(accentColor, Color.WHITE, 0.35f), 65)
        orbPaint.shader = RadialGradient(
            w * 0.80f, h * 0.78f, w * 0.56f,
            intArrayOf(glow2, Color.TRANSPARENT), null, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w * 0.80f, h * 0.78f, w * 0.56f, orbPaint)

        // Subtle quote mark
        val quotePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(accentColor, 150)
            textSize = 150f
            typeface = Typeface.SERIF
        }
        canvas.drawText("“", 92f, 345f, quotePaint)

        // Main lyric text
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF8FAFC.toInt()
            textSize = if (line.length > 75) 62f else 74f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setShadowLayer(18f, 0f, 6f, 0x66000000)
        }
        val layout = StaticLayout.Builder.obtain(line, 0, line.length, textPaint, w - 192)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(14f, 1.05f)
            .build()
        val textTop = ((h - layout.height) * 0.45f).coerceIn(360f, 680f)
        canvas.save()
        canvas.translate(96f, textTop)
        layout.draw(canvas)
        canvas.restore()

        // Track title & artist footer
        val accentBar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            strokeWidth = 6f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(96f, h - 240f, 196f, h - 240f, accentBar)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = 40f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val artistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB8E2E8F0.toInt()
            textSize = 32f
            typeface = Typeface.SANS_SERIF
        }
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x70CBD5E1.toInt()
            textSize = 24f
            letterSpacing = 0.12f
        }
        canvas.drawText(title.take(36), 96f, h - 180f, titlePaint)
        if (artist.isNotBlank()) {
            canvas.drawText(artist.take(44), 96f, h - 134f, artistPaint)
        }
        canvas.drawText("BEATWALL", 96f, h - 76f, brandPaint)

        val dir = File(context.cacheDir, "lyric_cards").apply { mkdirs() }
        val file = File(dir, "beatwall_lyric_card.png")
        try {
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
        return file
    }
}
