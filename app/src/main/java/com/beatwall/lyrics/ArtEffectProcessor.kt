package com.beatwall.lyrics

import android.graphics.Bitmap
import com.beatwall.lyrics.spotify.MoodPreset
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.HardwareRenderer
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.media.ImageReader
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

data class ProcessedArt(
    val coverArt: Bitmap,
    val blurredBackdrop: Bitmap,
    val primaryGlowColor: Int,
    val secondaryGlowColor: Int,
    val lyricAccentColor: Int,
    val moodGlowScale: Float = 1.0f,
    val moodBreathPeriodSec: Double = 14.0,
    val moodRegime: Int = 2,
    val isLightOnly: Boolean = false
)

data class CircadianTheme(
    val dayKey: Int,
    val minuteKey: Int,
    val backdrop: Bitmap,
    val primary: Int,
    val secondary: Int,
    val accent: Int,
    val horizonColor: Int,
    val particleKind: Int
)

class ArtEffectProcessor {
    private val blurWidth = 720
    private val blurHeight = 1560
    private val circWidth = 1080
    private val circHeight = 2340
    // Lazy-allocated pools: BeatWallEngine never allocates the 36 MB blur pool,
    // and MediaSessionTracker never allocates the 20 MB circadian sky bitmap!
    private val pool by lazy {
        arrayOf(
            Bitmap.createBitmap(blurWidth, blurHeight, Bitmap.Config.RGBA_F16),
            Bitmap.createBitmap(blurWidth, blurHeight, Bitmap.Config.RGBA_F16),
            Bitmap.createBitmap(blurWidth, blurHeight, Bitmap.Config.RGBA_F16),
            Bitmap.createBitmap(blurWidth, blurHeight, Bitmap.Config.RGBA_F16)
        )
    }
    private var poolIdx = 0
    private val lightPlaceholderBackdrop: Bitmap by lazy {
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF0A0D14.toInt()) }
    }

    private var circadianBitmapBacking: Bitmap? = null
    private val circadianBitmap: Bitmap
        get() = circadianBitmapBacking ?: Bitmap.createBitmap(circWidth, circHeight, Bitmap.Config.RGBA_F16)
            .also { circadianBitmapBacking = it }
    private var cachedCircadianTheme: CircadianTheme? = null

    fun releaseCircadian() {
        cachedCircadianTheme = null
        circadianBitmapBacking?.let { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
        circadianBitmapBacking = null
    }

    private data class SkyAnchor(val minute: Int, val primary: Int, val secondary: Int, val accent: Int)

    private val skyAnchors = listOf(
        SkyAnchor(240, 0xFF3730A3.toInt(), 0xFF1E1B4B.toInt(), 0xFFA5B4FC.toInt()),
        SkyAnchor(390, 0xFFD97706.toInt(), 0xFF7C2D12.toInt(), 0xFFFDBA74.toInt()),
        SkyAnchor(570, 0xFF0D9488.toInt(), 0xFF134E4A.toInt(), 0xFF5EEAD4.toInt()),
        SkyAnchor(810, 0xFF0284C7.toInt(), 0xFF1D4ED8.toInt(), 0xFFBAE6FD.toInt()),
        SkyAnchor(1050, 0xFFC2410C.toInt(), 0xFF701A75.toInt(), 0xFFFDA4AF.toInt()),
        SkyAnchor(1170, 0xFF6D28D9.toInt(), 0xFF1E1B4B.toInt(), 0xFFC4B5FD.toInt()),
        SkyAnchor(1320, 0xFF1E3A8A.toInt(), 0xFF065F46.toInt(), 0xFF6EE7B7.toInt())
    )

    // 256x256 softer matte film grain + dithering to eliminate OLED gradient banding
    private val grainPaint = Paint().apply {
        isDither = true
        val grainSize = 256
        val pixels = IntArray(grainSize * grainSize)
        val rng = Random(1707)
        for (i in pixels.indices) {
            val v = rng.nextInt(256)
            pixels[i] = Color.argb(6, v, v, v)
        }
        val grainBmp = Bitmap.createBitmap(pixels, grainSize, grainSize, Bitmap.Config.ARGB_8888)
        shader = BitmapShader(grainBmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    fun getCircadianTheme(dayOfMonth: Int, minuteOfDay: Int, sunAltDeg: Float = 35f, humidityPct: Int = 55): CircadianTheme {
        val existing = cachedCircadianTheme
        val refreshWindow = if (sunAltDeg in -14f..12f || minuteOfDay >= 1430 || minuteOfDay <= 10) 3 else 10
        if (existing != null && existing.dayKey == dayOfMonth && abs(minuteOfDay - existing.minuteKey) < refreshWindow) {
            return existing
        }

        // Physics-driven sky palette from real Sun Altitude (h)
        val (baseZenith, baseMid, baseHorizon, baseAccent) = when {
            sunAltDeg >= 25f -> {
                // Bright Crisp Afternoon
                arrayOf(0xFF1D4ED8.toInt(), 0xFF0284C7.toInt(), 0xFFBAE6FD.toInt(), 0xFF7DD3FC.toInt())
            }
            sunAltDeg >= 5f -> {
                val f = ((sunAltDeg - 5f) / 20f).coerceIn(0f, 1f)
                arrayOf(
                    ColorUtils.blendARGB(0xFF1E3A8A.toInt(), 0xFF1D4ED8.toInt(), f),
                    ColorUtils.blendARGB(0xFF3B82F6.toInt(), 0xFF0284C7.toInt(), f),
                    ColorUtils.blendARGB(0xFFFDE68A.toInt(), 0xFFBAE6FD.toInt(), f),
                    ColorUtils.blendARGB(0xFFFDBA74.toInt(), 0xFF7DD3FC.toInt(), f)
                )
            }
            sunAltDeg >= -2f -> {
                // Real Golden Hour / Sunset / Sunrise
                val f = ((sunAltDeg + 2f) / 7f).coerceIn(0f, 1f)
                arrayOf(
                    ColorUtils.blendARGB(0xFF1E1B4B.toInt(), 0xFF1E3A8A.toInt(), f),
                    ColorUtils.blendARGB(0xFF9D174D.toInt(), 0xFF3B82F6.toInt(), f),
                    ColorUtils.blendARGB(0xFFFB923C.toInt(), 0xFFFDE68A.toInt(), f),
                    ColorUtils.blendARGB(0xFFFDBA74.toInt(), 0xFFFBBF24.toInt(), f)
                )
            }
            sunAltDeg >= -12f -> {
                // Civil & Nautical Twilight
                val f = ((sunAltDeg + 12f) / 10f).coerceIn(0f, 1f)
                arrayOf(
                    ColorUtils.blendARGB(0xFF030712.toInt(), 0xFF1E1B4B.toInt(), f),
                    ColorUtils.blendARGB(0xFF0F172A.toInt(), 0xFF9D174D.toInt(), f),
                    ColorUtils.blendARGB(0xFF1E1B4B.toInt(), 0xFFFB923C.toInt(), f),
                    ColorUtils.blendARGB(0xFFA5B4FC.toInt(), 0xFFFDBA74.toInt(), f)
                )
            }
            else -> {
                // Deep Astronomical Night -> True OLED Pitch Black zenith below -18 deg
                val oledT = ((-12f - sunAltDeg) / 8f).coerceIn(0f, 1f)
                arrayOf(
                    ColorUtils.blendARGB(0xFF030612.toInt(), 0xFF000000.toInt(), oledT),
                    ColorUtils.blendARGB(0xFF0B132B.toInt(), 0xFF03050A.toInt(), oledT),
                    ColorUtils.blendARGB(0xFF1E293B.toInt(), 0xFF090D18.toInt(), oledT),
                    0xFF93C5FD.toInt()
                )
            }
        }

        val isDay = sunAltDeg > -2f
        val biome = NatureBiomes.getBlendedBiome(dayOfMonth, minuteOfDay)
        val biomeWeight = when {
            sunAltDeg > 10f -> 0.18f
            isDay -> 0.25f
            sunAltDeg < -12f -> 0.06f // Keep deep starry nights crisp cosmic indigo -> OLED black (never muddy brown)
            else -> 0.34f
        }
        var zenith = ColorUtils.blendARGB(baseZenith, biome.zenith, biomeWeight)
        if (sunAltDeg < -18f) {
            val oledPure = ((-18f - sunAltDeg) / 6f).coerceIn(0f, 1f)
            zenith = ColorUtils.blendARGB(zenith, 0xFF000000.toInt(), oledPure * 0.88f)
        }
        val midSky = ColorUtils.blendARGB(baseMid, biome.midSky, biomeWeight)
        val horizonWeight = when {
            isDay -> 0.16f
            sunAltDeg < -12f -> 0.08f
            else -> 0.32f
        }
        var paleHorizon = ColorUtils.blendARGB(baseHorizon, biome.horizon, horizonWeight)
        if (sunAltDeg in -5f..8f && humidityPct > 55) {
            val humWarmth = ((humidityPct - 55) / 45f).coerceIn(0f, 1f) * 0.28f
            paleHorizon = ColorUtils.blendARGB(paleHorizon, 0xFFEA580C.toInt(), humWarmth)
        }
        val accent = ColorUtils.blendARGB(baseAccent, biome.accent, 0.35f)

        val seaTop = if (isDay) {
            ColorUtils.blendARGB(paleHorizon, 0xFF0369A1.toInt(), 0.34f)
        } else {
            ColorUtils.blendARGB(0xFF040D1A.toInt(), paleHorizon, 0.30f)
        }
        val baseSeaDeep = if (isDay) {
            ColorUtils.blendARGB(0xFF0C3659.toInt(), midSky, 0.22f)
        } else {
            0xFF020612.toInt()
        }
        // Snell's Law shallow-water turquoise shift at high noon (> 30 deg sun altitude)
        val seaDeep = if (sunAltDeg > 30f) {
            val noonSnell = ((sunAltDeg - 30f) / 35f).coerceIn(0f, 1f)
            ColorUtils.blendARGB(baseSeaDeep, 0xFF0E7490.toInt(), noonSnell * 0.45f)
        } else {
            baseSeaDeep
        }
        val wetSand = if (isDay) {
            ColorUtils.blendARGB(0xFF1F2024.toInt(), paleHorizon, 0.12f)
        } else {
            0xFF06080D.toInt()
        }
        val shoreDark = if (isDay) 0xFF121316.toInt() else if (sunAltDeg < -18f) 0xFF000000.toInt() else 0xFF030508.toInt()

        val horizonY = circHeight * 0.69f
        val shoreY = circHeight * 0.85f

        val canvas = Canvas(circadianBitmap)
        // 1. Sky gradient (0 -> 66%)
        val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, horizonY,
                intArrayOf(zenith, midSky, paleHorizon),
                floatArrayOf(0f, 0.54f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, circWidth.toFloat(), horizonY, skyPaint)

        // 2. Calm Sea gradient (66% -> 85%)
        val seaPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = LinearGradient(
                0f, horizonY, 0f, shoreY,
                intArrayOf(seaTop, seaDeep),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, horizonY, circWidth.toFloat(), shoreY, seaPaint)

        // 3. Smooth muted wet-sand shoreline (85% -> 100%, dark enough for crisp dock labels)
        val shorePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = LinearGradient(
                0f, shoreY - 18f, 0f, circHeight.toFloat(),
                intArrayOf(seaDeep, wetSand, shoreDark),
                floatArrayOf(0f, 0.22f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, shoreY - 18f, circWidth.toFloat(), circHeight.toFloat(), shorePaint)
        // Top Icon Luminance Guard at solar noon so status bar & top app labels stay crisp
        if (isDay) {
            val guardPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, 0f, circHeight * 0.22f,
                    intArrayOf(0x0E04060A, Color.TRANSPARENT),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, circWidth.toFloat(), circHeight * 0.22f, guardPaint)
        }
        canvas.drawRect(0f, 0f, circWidth.toFloat(), circHeight.toFloat(), grainPaint)

        return CircadianTheme(
            dayKey = dayOfMonth,
            minuteKey = minuteOfDay,
            backdrop = circadianBitmap,
            primary = midSky,
            secondary = zenith,
            accent = accent,
            horizonColor = paleHorizon,
            particleKind = biome.particleKind
        ).also {
            cachedCircadianTheme = it
        }
    }

    @Synchronized
    fun processNotebookStudioFallback(titleSeed: String = ""): ProcessedArt {
        // 6 curated dual-host AI study palettes rotated deterministically by topic title so it stays fresh every day
        val themes = arrayOf(
            intArrayOf(0xFF38BDF8.toInt(), 0xFFA78BFA.toInt(), 0xFF0E7490.toInt(), 0xFF312E81.toInt()), // Cyan & Violet
            intArrayOf(0xFF34D399.toInt(), 0xFF38BDF8.toInt(), 0xFF065F46.toInt(), 0xFF0E7490.toInt()), // Emerald & Sky
            intArrayOf(0xFFFBBF24.toInt(), 0xFFFB7185.toInt(), 0xFF92400E.toInt(), 0xFF881337.toInt()), // Amber & Coral
            intArrayOf(0xFFF472B6.toInt(), 0xFF818CF8.toInt(), 0xFF831843.toInt(), 0xFF3730A3.toInt()), // Rose & Indigo
            intArrayOf(0xFF2DD4BF.toInt(), 0xFF60A5FA.toInt(), 0xFF115E59.toInt(), 0xFF1E3A8A.toInt()), // Teal & Cobalt
            intArrayOf(0xFFFB923C.toInt(), 0xFFC084FC.toInt(), 0xFF7C2D12.toInt(), 0xFF581C87.toInt())  // Sunset & Orchid
        )
        val idx = ((titleSeed.hashCode() and 0x7FFFFFFF) % themes.size)
        val hostA = themes[idx][0]
        val hostB = themes[idx][1]
        val deepA = themes[idx][2]
        val deepB = themes[idx][3]

        val cover = Bitmap.createBitmap(360, 360, Bitmap.Config.ARGB_8888)
        val c = Canvas(cover)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 360f, 360f,
                intArrayOf(0xFF0A0D18.toInt(), deepB, deepA),
                null, Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, 360f, 360f, bgPaint)
        val orbA = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(130f, 180f, 118f, intArrayOf(withAlpha(hostA, 200), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        }
        val orbB = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(230f, 180f, 118f, intArrayOf(withAlpha(hostB, 200), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        }
        c.drawCircle(130f, 180f, 118f, orbA)
        c.drawCircle(230f, 180f, 118f, orbB)
        // Minimalist dual-wave studio emblem inside cover art
        val waveP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 7f
            strokeCap = Paint.Cap.ROUND
            color = 0xEEFFFFFF.toInt()
        }
        val emPath = android.graphics.Path()
        for (k in 0..24) {
            val u = k / 24f
            val x = 68f + u * 224f
            val y = 180f + kotlin.math.sin(u * Math.PI * 3.0).toFloat() * 34f * kotlin.math.sin(u * Math.PI).toFloat()
            if (k == 0) emPath.moveTo(x, y) else emPath.lineTo(x, y)
        }
        c.drawPath(emPath, waveP)

        val targetSlot = pool[poolIdx]
        poolIdx = (poolIdx + 1) % pool.size
        val bc = Canvas(targetSlot)
        bc.drawColor(0xFF05070E.toInt())
        val g1 = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(blurWidth * 0.28f, blurHeight * 0.36f, blurWidth * 1.0f, intArrayOf(withAlpha(deepA, 170), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        }
        val g2 = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(blurWidth * 0.72f, blurHeight * 0.62f, blurWidth * 1.0f, intArrayOf(withAlpha(deepB, 165), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        }
        bc.drawRect(0f, 0f, blurWidth.toFloat(), blurHeight.toFloat(), g1)
        bc.drawRect(0f, 0f, blurWidth.toFloat(), blurHeight.toFloat(), g2)
        bc.drawRect(0f, 0f, blurWidth.toFloat(), blurHeight.toFloat(), grainPaint)
        cover.setHasMipMap(true)

        return ProcessedArt(
            coverArt = cover,
            blurredBackdrop = targetSlot,
            primaryGlowColor = hostA,
            secondaryGlowColor = hostB,
            lyricAccentColor = ColorUtils.blendARGB(hostA, Color.WHITE, 0.22f)
        )
    }

    private fun findSkyBrackets(minuteOfDay: Int): Triple<SkyAnchor, SkyAnchor, Float> {
        for (i in 0 until skyAnchors.lastIndex) {
            val a = skyAnchors[i]
            val b = skyAnchors[i + 1]
            if (minuteOfDay in a.minute..b.minute) {
                val t = (minuteOfDay - a.minute).toFloat() / (b.minute - a.minute).coerceAtLeast(1)
                return Triple(a, b, t)
            }
        }
        val night = skyAnchors.last()
        val preDawn = skyAnchors.first()
        val span = (1440 - night.minute) + preDawn.minute
        val elapsed = if (minuteOfDay >= night.minute) minuteOfDay - night.minute else (1440 - night.minute) + minuteOfDay
        return Triple(night, preDawn, (elapsed.toFloat() / span).coerceIn(0f, 1f))
    }

    @Synchronized
    fun process(
        rawCover: Bitmap,
        moodPreset: MoodPreset? = null,
        artistGenres: Set<String> = emptySet(),
        lightOnly: Boolean = false
    ): ProcessedArt {
        val palette = Palette.from(rawCover).maximumColorCount(16).generate()

        // BeatWall v25.4 — True Chromatic Accent Scoring:
        // Vivid cover accents (e.g. crimson red title on pale paper like Barsaat, warm headlights on Paaro)
        // cleanly beat muddy beige/grey backgrounds while ignoring 1px noise!
        val rankedChromatic = palette.swatches
            .filter { it.hsl[1] >= 0.26f && it.hsl[2] in 0.12f..0.86f }
            .sortedByDescending { sw ->
                val popWeight = Math.pow(sw.population.coerceAtLeast(1).toDouble(), 0.30)
                val sat = sw.hsl[1].toDouble()
                popWeight * (0.18 + sat * sat * sat * 5.2)
            }

        val rawPrimary = rankedChromatic.firstOrNull()?.rgb
            ?: palette.getVibrantColor(palette.getDarkVibrantColor(palette.getDominantColor(0xFF1E293B.toInt())))
        val rawSecondary = rankedChromatic.firstOrNull { sw ->
            val h1 = FloatArray(3); Color.colorToHSV(rawPrimary, h1)
            val dh = abs(sw.hsl[0] - h1[0]).let { if (it > 180f) 360f - it else it }
            dh >= 24f
        }?.rgb ?: palette.getDarkVibrantColor(palette.getMutedColor(palette.getDarkMutedColor(0xFF0F172A.toInt())))
        val rawAccent = rankedChromatic.firstOrNull()?.rgb
            ?: palette.getLightVibrantColor(palette.getVibrantColor(0xFF7DD3FC.toInt()))

        fun enrichJewelGlow(col: Int, maxV: Float, minV: Float): Int {
            val hsv = FloatArray(3)
            Color.colorToHSV(col, hsv)
            if (hsv[1] > 0.08f) {
                hsv[1] = hsv[1].coerceIn(0.68f, 0.98f)
                hsv[2] = hsv[2].coerceIn(minV, maxV)
            } else {
                hsv[2] = hsv[2].coerceIn(0.24f, maxV * 0.65f)
            }
            return Color.HSVToColor(hsv)
        }

        val primaryGlow = enrichJewelGlow(rawPrimary, maxV = 0.86f, minV = 0.42f)
        val secondaryGlow = enrichJewelGlow(rawSecondary, maxV = 0.74f, minV = 0.34f)

        val bestRaw = rankedChromatic.firstOrNull()?.rgb
            ?: palette.vibrantSwatch?.rgb
            ?: palette.lightVibrantSwatch?.rgb
            ?: palette.dominantSwatch?.rgb
            ?: rawAccent
        val finalHsv = FloatArray(3)
        Color.colorToHSV(bestRaw, finalHsv)
        if (finalHsv[1] > 0.08f) {
            finalHsv[1] = finalHsv[1].coerceIn(0.76f, 0.98f)
        } else {
            // Keep genuinely monochrome/dark covers sleek warm silver-champagne instead of forcing artificial teal
            finalHsv[1] = 0.14f
            finalHsv[0] = 38f
        }
        finalHsv[2] = finalHsv[2].coerceIn(0.92f, 1.0f)
        var accentGlow = Color.HSVToColor(finalHsv)
        var guard = 0
        while (ColorUtils.calculateLuminance(accentGlow) < 0.38 && guard < 6) {
            accentGlow = ColorUtils.blendARGB(accentGlow, Color.WHITE, 0.14f)
            guard++
        }

        val domLum = ColorUtils.calculateLuminance(palette.dominantSwatch?.rgb ?: 0xFF202020.toInt())
        val isBrightWhiteCover = domLum > 0.62

        val targetSlot = if (lightOnly) {
            lightPlaceholderBackdrop
        } else {
            val slot = pool[poolIdx]
            poolIdx = (poolIdx + 1) % pool.size
            renderBlurredBackdrop(rawCover, slot, primaryGlow, secondaryGlow, isBrightWhiteCover)
            slot
        }
        val crispCover = scaleSquareCover(rawCover, if (lightOnly) 512 else 720)

        val domHsl = rankedChromatic.firstOrNull()?.hsl ?: palette.dominantSwatch?.hsl ?: palette.vibrantSwatch?.hsl
        val hue = domHsl?.getOrNull(0) ?: 210f
        val sat = domHsl?.getOrNull(1) ?: 0.35f
        val genreJoined = if (artistGenres.isNotEmpty()) artistGenres.joinToString(" ").lowercase() else ""
        val (moodScale, breathSec, regime) = when {
            moodPreset == MoodPreset.SOOTHING || genreJoined.contains("sleep") || genreJoined.contains("ambient") || genreJoined.contains("nature") ->
                Triple(0.88f, 20.0, 0) // Serene slow Night Calm breathing
            moodPreset == MoodPreset.CLASSICAL || moodPreset == MoodPreset.SACRED || genreJoined.contains("classical") || genreJoined.contains("hindustani") ->
                Triple(0.96f, 17.5, 1) // Flowing silk drift for Classical & Sacred
            moodPreset == MoodPreset.DJ_EDM || moodPreset == MoodPreset.MASHUPS || moodPreset == MoodPreset.ENERGETIC ||
                moodPreset == MoodPreset.SHAKTI_TANDAV || moodPreset == MoodPreset.SAMBALPURI ||
                genreJoined.contains("edm") || genreJoined.contains("hip hop") ->
                Triple(1.18f, 10.5, 2) // Crisp kinetic pulse regardless of cover brightness
            sat < 0.14f -> Triple(0.90f, 16.0, 0)                // Deep Breathing Halo (monochrome covers only)
            hue <= 55f || hue >= 330f -> Triple(1.06f, 15.0, 1)  // Aurora Silk Drift
            sat > 0.50f -> Triple(1.18f, 12.5, 2)                // Binary Orbital Nebula
            else -> Triple(1.08f, 13.5, 2)
        }

        return ProcessedArt(
            coverArt = crispCover,
            blurredBackdrop = targetSlot,
            primaryGlowColor = primaryGlow,
            secondaryGlowColor = secondaryGlow,
            lyricAccentColor = accentGlow,
            moodGlowScale = moodScale,
            moodBreathPeriodSec = breathSec,
            moodRegime = regime,
            isLightOnly = lightOnly
        )
    }

    private fun renderBlurredBackdrop(
        src: Bitmap,
        dest: Bitmap,
        primaryGlow: Int,
        secondaryGlow: Int,
        isBrightWhiteCover: Boolean = false
    ) {
        val blurred = gpuBlurToBitmap(src, blurWidth, blurHeight, radius = 68f)
        val canvas = Canvas(dest)
        canvas.drawColor(0xFF060810.toInt())

        if (blurred != null) {
            val satMatrix = ColorMatrix().apply { setSaturation(1.65f) }
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
                alpha = 245
                colorFilter = ColorMatrixColorFilter(satMatrix)
            }
            canvas.drawBitmap(blurred, null, Rect(0, 0, blurWidth, blurHeight), paint)
            blurred.recycle()
        }

        val glowPaint1 = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(
                blurWidth * 0.28f, blurHeight * 0.34f, blurWidth * 0.96f,
                intArrayOf(withAlpha(primaryGlow, 175), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
        }
        val glowPaint2 = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(
                blurWidth * 0.74f, blurHeight * 0.64f, blurWidth * 0.96f,
                intArrayOf(withAlpha(secondaryGlow, 160), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, blurWidth.toFloat(), blurHeight.toFloat(), glowPaint1)
        canvas.drawRect(0f, 0f, blurWidth.toFloat(), blurHeight.toFloat(), glowPaint2)

        // BeatWall v25.2 — Pre-bake Deep Velvet OLED Contrast Veil + Radial Cinema Vignette ONCE per song
        // Eliminates 2 full-screen QHD+ GPU overdraw passes on every single frame (40% less pixel fill-rate)!
        val bgLum = (ColorUtils.calculateLuminance(primaryGlow) * 0.65 +
            ColorUtils.calculateLuminance(secondaryGlow) * 0.35).toFloat()
        val tmpHsv = FloatArray(3)
        Color.colorToHSV(primaryGlow, tmpHsv)
        val pSat = tmpHsv[1]
        Color.colorToHSV(secondaryGlow, tmpHsv)
        val avgSat = pSat * 0.65f + tmpHsv[1] * 0.35f
        val paleBoost = ((bgLum - 0.16f) / 0.45f).coerceIn(0f, 1f) * 0.36f
        val bwBoost = ((0.24f - avgSat) / 0.24f).coerceIn(0f, 1f) * 0.24f
        val whiteBonus = if (isBrightWhiteCover) 0.12f else 0f
        val veilFrac = (0.38f + maxOf(paleBoost, bwBoost) + whiteBonus).coerceIn(0.38f, 0.80f)
        val veilAlpha = (veilFrac * 255f).toInt().coerceIn(0, 212)
        canvas.drawColor(Color.argb(veilAlpha, 5, 6, 13))

        val radialVig = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(
                blurWidth * 0.5f, blurHeight * 0.46f, blurHeight * 0.72f,
                intArrayOf(0x00000000, 0x2603040A, 0x72020308),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, blurWidth.toFloat(), blurHeight.toFloat(), radialVig)
        canvas.drawRect(0f, 0f, blurWidth.toFloat(), blurHeight.toFloat(), grainPaint)
    }

    private fun gpuBlurToBitmap(src: Bitmap, w: Int, h: Int, radius: Float): Bitmap? {
        var imageReader: ImageReader? = null
        var renderer: HardwareRenderer? = null
        var image: android.media.Image? = null
        var hwBuffer: HardwareBuffer? = null
        var hwBmp: Bitmap? = null
        return try {
            imageReader = ImageReader.newInstance(
                w, h, PixelFormat.RGBA_8888, 1,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT
            )
            renderer = HardwareRenderer()
            val node = RenderNode("BeatWallBlur").apply {
                setPosition(0, 0, w, h)
                setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
            }
            val recCanvas = node.beginRecording()
            val scale = max(w.toFloat() / src.width, h.toFloat() / src.height)
            val dw = src.width * scale
            val dh = src.height * scale
            val left = (w - dw) / 2f
            val top = (h - dh) / 2f
            recCanvas.drawBitmap(
                src, null,
                android.graphics.RectF(left, top, left + dw, top + dh),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
            node.endRecording()

            renderer.setSurface(imageReader.surface)
            renderer.setContentRoot(node)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()

            image = imageReader.acquireNextImage()
            hwBuffer = image?.hardwareBuffer
            hwBmp = if (hwBuffer != null) Bitmap.wrapHardwareBuffer(hwBuffer, null) else null
            hwBmp?.copy(Bitmap.Config.ARGB_8888, false)
        } catch (_: Exception) {
            Bitmap.createScaledBitmap(src, w, h, true)
        } finally {
            try { hwBmp?.recycle() } catch (_: Exception) {}
            try { hwBuffer?.close() } catch (_: Exception) {}
            try { image?.close() } catch (_: Exception) {}
            try { renderer?.destroy() } catch (_: Exception) {}
            try { imageReader?.close() } catch (_: Exception) {}
        }
    }

    private fun scaleSquareCover(src: Bitmap, size: Int): Bitmap {
        val side = minOf(src.width, src.height)
        val x = (src.width - side) / 2
        val y = (src.height - side) / 2
        val cropped = Bitmap.createBitmap(src, x, y, side, side)
        val scaled = Bitmap.createScaledBitmap(cropped, size, size, true)
        scaled.setHasMipMap(true)
        if (cropped !== src && cropped !== scaled) cropped.recycle()
        return scaled
    }

    private fun clampLuminance(color: Int, maxV: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        if (hsv[2] > maxV) hsv[2] = maxV
        if (hsv[1] < 0.35f) hsv[1] = 0.45f
        return Color.HSVToColor(hsv)
    }

    private fun ensureVibrantAccent(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        if (hsv[2] < 0.80f) hsv[2] = 0.92f
        if (hsv[1] < 0.40f) hsv[1] = 0.65f
        return Color.HSVToColor(hsv)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
    }
}
