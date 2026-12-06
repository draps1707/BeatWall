package com.beatwall.lyrics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * BeatWall v18.0 — Living Aura Canvas Vault
 *
 * Powers Aura using BeatWall's exact beloved Music-Backdrop optical principle:
 * tiny 256x512 creamy Gaussian-blurred multi-color canvases (~25 KB on disk, ~0.5 MB in RAM,
 * 0.1 ms GPU draw cost) sourced from 3 ever-changing pools:
 *   1. Living Music Memory: every song played on Spotify/YT Music auto-saves its blurred art (up to 60)
 *   2. User Gallery Seeds: optional favorite photos/paintings imported via 1-tap picker
 *   3. 24 Handcrafted Painterly Moods: asymmetric multi-color compositions (Ink-in-Water,
 *      Bioluminescent Ocean, Rainy Neon Bokeh, Molten Gold & Obsidian, OnePlus Fluid,
 *      Bhajan/Devotional Jewel Prisms) pre-blurred with real multi-pass Gaussian blur
 */
class AuraCanvasVault private constructor(private val appContext: Context) {

    data class AuraSeedSpec(
        val id: String,
        val bg: Int,
        val colors: IntArray,
        val shadows: IntArray,
        val seed: Long
    )

    companion object {
        const val CANVAS_W = 256
        const val CANVAS_H = 512
        private const val MAX_MUSIC_ECHOES = 60

        // 24 richly contrasting, asymmetric painterly color stories (inspired by the user's favorite music backdrops & art references)
        private val PAINTERLY_SPECS = listOf(
            // 1-6: Inspired by user's favorite vibrant music screenshots (Bhajan Clubbing, Shree Ram Janki, Aigiri Nandini, Shiv Tandav, Kaalbhairav, Pawansut)
            AuraSeedSpec("p_01_ram_prism", 0xFF1A072B.toInt(), intArrayOf(0xFFE81CE8.toInt(), 0xFF5B21B6.toInt(), 0xFFFA6846.toInt(), 0xFF38BDF8.toInt(), 0xFFFFBA96.toInt()), intArrayOf(0xCC0D0418.toInt(), 0xBB190624.toInt()), 101L),
            AuraSeedSpec("p_02_bhajan_fiesta", 0xFF1E1218.toInt(), intArrayOf(0xFFF59E0B.toInt(), 0xFFEC4899.toInt(), 0xFF0EA5E9.toInt(), 0xFF7C3AED.toInt(), 0xFFFB7185.toInt()), intArrayOf(0xCC120A12.toInt(), 0xBB1C0F14.toInt()), 202L),
            AuraSeedSpec("p_03_tandav_ember", 0xFF1F0604.toInt(), intArrayOf(0xFFDC2626.toInt(), 0xFFEA580C.toInt(), 0xFFF59E0B.toInt(), 0xFF7F1D1D.toInt(), 0xFFFDE047.toInt()), intArrayOf(0xCC140402.toInt(), 0xBB240A04.toInt()), 303L),
            AuraSeedSpec("p_04_aigiri_amber", 0xFF1E0E04.toInt(), intArrayOf(0xFFF97316.toInt(), 0xFFD97706.toInt(), 0xFFB91C1C.toInt(), 0xFFFACC15.toInt(), 0xFF7C2D12.toInt()), intArrayOf(0xCC140802.toInt(), 0xBB261204.toInt()), 404L),
            AuraSeedSpec("p_05_kaalbhairav_indigo", 0xFF081426.toInt(), intArrayOf(0xFF0284C7.toInt(), 0xFF1D4ED8.toInt(), 0xFFBE185D.toInt(), 0xFF7E22CE.toInt(), 0xFF38BDF8.toInt()), intArrayOf(0xCC040A16.toInt(), 0xBB0C1224.toInt()), 505L),
            AuraSeedSpec("p_06_pawansut_jade", 0xFF0B1F1C.toInt(), intArrayOf(0xFF10B981.toInt(), 0xFF0D9488.toInt(), 0xFF34D399.toInt(), 0xFF0F766E.toInt(), 0xFFA7F3D0.toInt()), intArrayOf(0xCC051412.toInt(), 0xBB0A1C1A.toInt()), 606L),

            // 7-12: Ink-in-Water on Pitch Black & Bioluminescent Ocean & Rainy Neon Bokeh & Molten Gold
            AuraSeedSpec("p_07_ink_bloom", 0xFF05050A.toInt(), intArrayOf(0xFFFF2E93.toInt(), 0xFF00E5FF.toInt(), 0xFFFACC15.toInt(), 0xFF8B5CF6.toInt(), 0xFFFB7185.toInt()), intArrayOf(0xDD020206.toInt(), 0xCC06040C.toInt()), 707L),
            AuraSeedSpec("p_08_biolum_ocean", 0xFF040A16.toInt(), intArrayOf(0xFF00D4FF.toInt(), 0xFF0284C7.toInt(), 0xFFF59E0B.toInt(), 0xFF1E3A8A.toInt(), 0xFF67E8F9.toInt()), intArrayOf(0xDD02060E.toInt(), 0xCC08101C.toInt()), 808L),
            AuraSeedSpec("p_09_rainy_neon", 0xFF0C0908.toInt(), intArrayOf(0xFFF97316.toInt(), 0xFFFBBF24.toInt(), 0xFFEF4444.toInt(), 0xFF38BDF8.toInt(), 0xFFFDE68A.toInt()), intArrayOf(0xDD070505.toInt(), 0xCC120D0A.toInt()), 909L),
            AuraSeedSpec("p_10_molten_gold", 0xFF0E0903.toInt(), intArrayOf(0xFFF59E0B.toInt(), 0xFFD97706.toInt(), 0xFFFDE047.toInt(), 0xFF92400E.toInt(), 0xFFFFFBEB.toInt()), intArrayOf(0xDD080502.toInt(), 0xCC1A1004.toInt()), 1010L),
            AuraSeedSpec("p_11_oneplus_coral", 0xFF14071A.toInt(), intArrayOf(0xFFFF3366.toInt(), 0xFF7C3AED.toInt(), 0xFF06B6D4.toInt(), 0xFFFF9E00.toInt(), 0xFFF472B6.toInt()), intArrayOf(0xCC0B0412.toInt(), 0xBB160820.toInt()), 1111L),
            AuraSeedSpec("p_12_liquid_glass", 0xFF0B141E.toInt(), intArrayOf(0xFF22D3EE.toInt(), 0xFFC084FC.toInt(), 0xFFF9A8D4.toInt(), 0xFF34D399.toInt(), 0xFFFDE68A.toInt()), intArrayOf(0xCC060C14.toInt(), 0xBB0D1622.toInt()), 1212L),

            // 13-18: Deep Atmospheric & Cinematic Moods (Aurora, Sunset Canyon, Royal Amethyst, Sakura Dusk, Lagoon, Crimson Silk)
            AuraSeedSpec("p_13_arctic_veil", 0xFF041016.toInt(), intArrayOf(0xFF00FFA3.toInt(), 0xFF06B6D4.toInt(), 0xFF8B5CF6.toInt(), 0xFFEC4899.toInt(), 0xFF6EE7B7.toInt()), intArrayOf(0xDD02090D.toInt(), 0xCC08121E.toInt()), 1313L),
            AuraSeedSpec("p_14_desert_dusk", 0xFF180A14.toInt(), intArrayOf(0xFFFB7185.toInt(), 0xFFF97316.toInt(), 0xFF6366F1.toInt(), 0xFFFBBF24.toInt(), 0xFF9333EA.toInt()), intArrayOf(0xCC10060D.toInt(), 0xBB1C0C16.toInt()), 1414L),
            AuraSeedSpec("p_15_royal_amethyst", 0xFF0D051C.toInt(), intArrayOf(0xFF9333EA.toInt(), 0xFFD946EF.toInt(), 0xFF4F46E5.toInt(), 0xFF38BDF8.toInt(), 0xFFE879F9.toInt()), intArrayOf(0xDD070312.toInt(), 0xCC120824.toInt()), 1515L),
            AuraSeedSpec("p_16_sakura_night", 0xFF160812.toInt(), intArrayOf(0xFFF472B6.toInt(), 0xFFEC4899.toInt(), 0xFF818CF8.toInt(), 0xFFFDA4AF.toInt(), 0xFF4C1D95.toInt()), intArrayOf(0xCC0D050B.toInt(), 0xBB1A0A16.toInt()), 1616L),
            AuraSeedSpec("p_17_tropical_lagoon", 0xFF051822.toInt(), intArrayOf(0xFF06B6D4.toInt(), 0xFF10B981.toInt(), 0xFF3B82F6.toInt(), 0xFFFACC15.toInt(), 0xFF67E8F9.toInt()), intArrayOf(0xCC030F16.toInt(), 0xBB071A24.toInt()), 1717L),
            AuraSeedSpec("p_18_velvet_ruby", 0xFF1A040C.toInt(), intArrayOf(0xFFE11D48.toInt(), 0xFF9F1239.toInt(), 0xFFF59E0B.toInt(), 0xFF7E22CE.toInt(), 0xFFFB7185.toInt()), intArrayOf(0xDD100207.toInt(), 0xCC1E060E.toInt()), 1818L),

            // 19-24: Rich High-Contrast Night & Jewel Palettes
            AuraSeedSpec("p_19_cobalt_ember", 0xFF070C1E.toInt(), intArrayOf(0xFF2563EB.toInt(), 0xFF0EA5E9.toInt(), 0xFFF97316.toInt(), 0xFFDC2626.toInt(), 0xFF93C5FD.toInt()), intArrayOf(0xDD040714.toInt(), 0xCC0B1024.toInt()), 1919L),
            AuraSeedSpec("p_20_emerald_gold", 0xFF061610.toInt(), intArrayOf(0xFF059669.toInt(), 0xFF10B981.toInt(), 0xFFF59E0B.toInt(), 0xFFFDE047.toInt(), 0xFF047857.toInt()), intArrayOf(0xDD030D09.toInt(), 0xCC081A12.toInt()), 2020L),
            AuraSeedSpec("p_21_cyber_orchid", 0xFF0A0618.toInt(), intArrayOf(0xFF00F0FF.toInt(), 0xFFFF2E93.toInt(), 0xFF7B2FFF.toInt(), 0xFF06B6D4.toInt(), 0xFFF9A8D4.toInt()), intArrayOf(0xDD05030E.toInt(), 0xCC0E0820.toInt()), 2121L),
            AuraSeedSpec("p_22_autumn_copper", 0xFF180C06.toInt(), intArrayOf(0xFFEA580C.toInt(), 0xFFB45309.toInt(), 0xFFE11D48.toInt(), 0xFFFBBF24.toInt(), 0xFF78350F.toInt()), intArrayOf(0xDD0F0703.toInt(), 0xCC1C0E08.toInt()), 2222L),
            AuraSeedSpec("p_23_midnight_iris", 0xFF060918.toInt(), intArrayOf(0xFF4F46E5.toInt(), 0xFF06B6D4.toInt(), 0xFFA855F7.toInt(), 0xFF38BDF8.toInt(), 0xFFC4B5FD.toInt()), intArrayOf(0xDD030510.toInt(), 0xCC090C1E.toInt()), 2323L),
            AuraSeedSpec("p_24_sunburst_plum", 0xFF1A0716.toInt(), intArrayOf(0xFFC026D3.toInt(), 0xFFF97316.toInt(), 0xFFFACC15.toInt(), 0xFF7E22CE.toInt(), 0xFFFB7185.toInt()), intArrayOf(0xDD10040E.toInt(), 0xCC1F091A.toInt()), 2424L)
        )

        @Volatile
        private var instance: AuraCanvasVault? = null

        fun getInstance(context: Context): AuraCanvasVault {
            return instance ?: synchronized(this) {
                instance ?: AuraCanvasVault(context.applicationContext).also { instance = it }
            }
        }
    }

    private val vaultDir = File(appContext.filesDir, "aura_vault_v18").apply { mkdirs() }
    // 4-slot RAM LRU cache (4 x 0.5 MB = 2.0 MB total RAM) — prevents mid-crossfade eviction!
    private val memCache = object : LruCache<String, Bitmap>(4) {}
    private val ioExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var cachedKeys: List<String> = emptyList()

    @Volatile
    private var latestMusicKey: String? = null

    init {
        refreshKeyList()
        ensurePainterlyBankAsync()
    }

    fun allKeys(): List<String> = cachedKeys

    fun lastSavedMusicKey(): String? = latestMusicKey

    fun counts(): Triple<Int, Int, Int> {
        var painterly = 0; var music = 0; var user = 0
        for (k in cachedKeys) {
            when {
                k.startsWith("music_") -> music++
                k.startsWith("user_") -> user++
                else -> painterly++
            }
        }
        return Triple(painterly, music, user)
    }

    private fun refreshKeyList() {
        val files = vaultDir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") && f.length() > 1024L }
        cachedKeys = files?.map { it.name }?.sorted() ?: emptyList()
    }

    /** Non-blocking RAM lookup for render thread; schedules background decode if needed. */
    fun getCanvas(key: String): Bitmap? {
        memCache.get(key)?.let { if (!it.isRecycled) return it }
        loadAsync(key)
        return null
    }

    fun prefetch(key: String) {
        if (memCache.get(key) != null) return
        loadAsync(key)
    }

    private fun loadAsync(key: String) {
        ioExecutor.execute {
            if (memCache.get(key) != null) return@execute
            try {
                val f = File(vaultDir, key)
                if (!f.exists()) return@execute
                val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                val bmp = BitmapFactory.decodeFile(f.absolutePath, opts)
                if (bmp != null) memCache.put(key, bmp)
            } catch (_: Throwable) {
            }
        }
    }

    /** Auto-saves every song's blurred backdrop into Aura's Living Music Memory (~25 KB each, max 60). */
    fun saveFromMusicArt(trackKey: String?, art: ProcessedArt?) {
        val src = art?.blurredBackdrop ?: return
        if (src.isRecycled) return
        val safeHash = abs((trackKey ?: src.hashCode().toString()).hashCode())
        val key = "music_${safeHash}.jpg"
        val target = File(vaultDir, key)
        latestMusicKey = key
        if (target.exists() && target.length() > 1024L) return

        // Snapshot a tiny scaled copy safely before handing off to background thread
        val copy = try {
            Bitmap.createScaledBitmap(src, CANVAS_W, CANVAS_H, true)
        } catch (_: Throwable) {
            return
        }
        ioExecutor.execute {
            try {
                val tmp = File(vaultDir, "$key.tmp")
                FileOutputStream(tmp).use { fos ->
                    copy.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                }
                if (target.exists()) target.delete()
                tmp.renameTo(target)
                pruneMusicEchoes()
                refreshKeyList()
            } catch (_: Throwable) {
            } finally {
                copy.recycle()
            }
        }
    }

    /** Imports user-chosen gallery photos into creamy Apple-Music-style blurred Aura canvases. */
    fun importFromUris(uris: List<Uri>, onDone: (Int) -> Unit) {
        ioExecutor.execute {
            var imported = 0
            for (uri in uris) {
                try {
                    val raw = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    } ?: continue
                    val blurred = buildBlurredCanvasFromBitmap(raw)
                    raw.recycle()
                    val key = "user_${System.currentTimeMillis()}_${imported}.jpg"
                    val target = File(vaultDir, key)
                    FileOutputStream(target).use { fos ->
                        blurred.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                    }
                    blurred.recycle()
                    imported++
                } catch (_: Throwable) {
                }
            }
            refreshKeyList()
            onDone(imported)
        }
    }

    private fun pruneMusicEchoes() {
        val musicFiles = vaultDir.listFiles { f -> f.isFile && f.name.startsWith("music_") && f.name.endsWith(".jpg") }
            ?.sortedBy { it.lastModified() } ?: return
        val excess = musicFiles.size - MAX_MUSIC_ECHOES
        if (excess > 0) {
            for (i in 0 until excess) {
                musicFiles[i].delete()
            }
        }
    }

    /** Generates the 24 handcrafted painterly multi-color blurred canvases once offline (~600 KB total). */
    private fun ensurePainterlyBankAsync() {
        ioExecutor.execute {
            // One-time v18.1 upgrade marker: regenerates ONLY painterly p_*.jpg with bolder contrast (preserves all music & user photos!)
            val marker = File(vaultDir, ".painterly_v181")
            val forceRebuild = !marker.exists()
            var createdAny = false
            for (spec in PAINTERLY_SPECS) {
                val key = "${spec.id}.jpg"
                val f = File(vaultDir, key)
                if (!forceRebuild && f.exists() && f.length() > 1024L) continue
                try {
                    val bmp = renderPainterlySeed(spec)
                    val tmp = File(vaultDir, "$key.tmp")
                    FileOutputStream(tmp).use { fos ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, 92, fos)
                    }
                    bmp.recycle()
                    if (f.exists()) f.delete()
                    tmp.renameTo(f)
                    memCache.remove(key)
                    createdAny = true
                } catch (_: Throwable) {
                }
            }
            if (forceRebuild) {
                try { marker.writeText("v18.1") } catch (_: Throwable) {}
            }
            if (createdAny) refreshKeyList()
        }
    }

    private fun renderPainterlySeed(spec: AuraSeedSpec): Bitmap {
        // Draw asymmetric organic color islands + deep shadow pockets at small size, then multi-pass Gaussian blur!
        val w = 96
        val h = 192
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(small)
        c.drawColor(spec.bg)

        var s = spec.seed * 6364136223846793005L + 1442695040888963407L
        fun nextF(): Float {
            s = s * 6364136223846793005L + 1442695040888963407L
            return ((s ushr 33).toInt() and 0x7FFFFFFF) / 2147483647.0f
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // 7 bold, well-separated asymmetric color islands so distinct hues stay punchy instead of muddying
        val anchorsX = floatArrayOf(0.18f, 0.82f, 0.24f, 0.78f, 0.50f, 0.16f, 0.84f)
        val anchorsY = floatArrayOf(0.16f, 0.24f, 0.52f, 0.58f, 0.36f, 0.84f, 0.80f)
        for (i in 0 until 7) {
            val col = spec.colors[i % spec.colors.size]
            val cx = (anchorsX[i] + (nextF() - 0.5f) * 0.22f).coerceIn(0.06f, 0.94f) * w
            val cy = (anchorsY[i] + (nextF() - 0.5f) * 0.18f).coerceIn(0.06f, 0.94f) * h
            val rad = (0.44f + nextF() * 0.34f) * w
            paint.shader = RadialGradient(
                cx, cy, rad,
                intArrayOf(col, (col and 0x00FFFFFF) or 0xCC000000.toInt(), 0x00000000),
                floatArrayOf(0f, 0.44f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cy, rad, paint)
        }
        // 4 deep asymmetric OLED shadow pockets so colors pop with real album-art contrast
        for (i in 0 until 4) {
            val sh = (spec.shadows[i % spec.shadows.size] and 0x00FFFFFF) or 0xE6000000.toInt()
            val cx = (0.12f + nextF() * 0.76f) * w
            val cy = (0.10f + nextF() * 0.80f) * h
            val rad = (0.40f + nextF() * 0.36f) * w
            paint.shader = RadialGradient(
                cx, cy, rad,
                intArrayOf(sh, (sh and 0x00FFFFFF) or 0x88000000.toInt(), 0x00000000),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cy, rad, paint)
        }

        // Preserve distinct color regions & deep shadows (radius 7, 2 passes = creamy but never flat soup)
        fastBoxBlur(small, radius = 7, passes = 2)
        val out = Bitmap.createScaledBitmap(small, CANVAS_W, CANVAS_H, true)
        small.recycle()
        return out
    }

    private fun buildBlurredCanvasFromBitmap(raw: Bitmap): Bitmap {
        val w = 96
        val h = 192
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(small)
        val targetAspect = w.toFloat() / h.toFloat()
        val srcAspect = raw.width.toFloat() / raw.height.toFloat()
        val srcRect = if (srcAspect > targetAspect) {
            val cw = (raw.height * targetAspect).toInt().coerceIn(1, raw.width)
            val l = (raw.width - cw) / 2
            Rect(l, 0, l + cw, raw.height)
        } else {
            val ch = (raw.width / targetAspect).toInt().coerceIn(1, raw.height)
            val t = (raw.height - ch) / 2
            Rect(0, t, raw.width, t + ch)
        }
        // Boost vibrance & OLED contrast slightly like ArtEffectProcessor
        val sat = ColorMatrix().apply { setSaturation(1.38f) }
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(sat)
        }
        c.drawBitmap(raw, srcRect, RectF(0f, 0f, w.toFloat(), h.toFloat()), p)
        fastBoxBlur(small, radius = 12, passes = 3)
        val out = Bitmap.createScaledBitmap(small, CANVAS_W, CANVAS_H, true)
        small.recycle()
        return out
    }

    /** Ultra-fast separable box blur (3 passes = true Gaussian optical blur on tiny 96x192 buffer in ~2ms!). */
    private fun fastBoxBlur(bmp: Bitmap, radius: Int, passes: Int) {
        val w = bmp.width
        val h = bmp.height
        val pix = IntArray(w * h)
        val tmp = IntArray(w * h)
        bmp.getPixels(pix, 0, w, 0, 0, w, h)
        val div = radius * 2 + 1
        repeat(passes) {
            // Horizontal pass
            for (y in 0 until h) {
                val row = y * w
                var rSum = 0; var gSum = 0; var bSum = 0
                for (dx in -radius..radius) {
                    val p = pix[row + dx.coerceIn(0, w - 1)]
                    rSum += (p ushr 16) and 0xFF
                    gSum += (p ushr 8) and 0xFF
                    bSum += p and 0xFF
                }
                for (x in 0 until w) {
                    tmp[row + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val outP = pix[row + (x - radius).coerceIn(0, w - 1)]
                    val inP = pix[row + (x + radius + 1).coerceIn(0, w - 1)]
                    rSum += ((inP ushr 16) and 0xFF) - ((outP ushr 16) and 0xFF)
                    gSum += ((inP ushr 8) and 0xFF) - ((outP ushr 8) and 0xFF)
                    bSum += (inP and 0xFF) - (outP and 0xFF)
                }
            }
            // Vertical pass
            for (x in 0 until w) {
                var rSum = 0; var gSum = 0; var bSum = 0
                for (dy in -radius..radius) {
                    val p = tmp[dy.coerceIn(0, h - 1) * w + x]
                    rSum += (p ushr 16) and 0xFF
                    gSum += (p ushr 8) and 0xFF
                    bSum += p and 0xFF
                }
                for (y in 0 until h) {
                    pix[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val outP = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
                    val inP = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                    rSum += ((inP ushr 16) and 0xFF) - ((outP ushr 16) and 0xFF)
                    gSum += ((inP ushr 8) and 0xFF) - ((outP ushr 8) and 0xFF)
                    bSum += (inP and 0xFF) - (outP and 0xFF)
                }
            }
        }
        bmp.setPixels(pix, 0, w, 0, 0, w, h)
    }
}
