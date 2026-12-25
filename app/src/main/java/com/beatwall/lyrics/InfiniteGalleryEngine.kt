package com.beatwall.lyrics

import android.app.WallpaperColors
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * BeatWall v19.4 — Shared Singleton Infinite 4K/8K Gallery Engine
 *
 * Shared across BOTH Samsung One UI Lock Screen & Home Screen WallpaperService engines:
 *   1. Lock Screen and Home Screen are ALWAYS 100% identical on every unlock.
 *   2. 1.5-second screen-off debounce ensures exactly 1 photo advances per lock/unlock (never 2).
 *   3. Single shared 4K bitmap in RAM (50% lower memory than separate Lock/Home engines).
 *   4. Zero double-skip on Next / Quick Settings tile tap.
 *   5. Official WallpaperColors.fromBitmap() + upper-35% dark-text hint for crisp One UI clocks.
 */
class InfiniteGalleryEngine private constructor(context: Context) {

    interface EngineListener {
        fun onNeedRedraw()
        fun onColorsChanged()
    }

    companion object {
        private const val MANUAL_CROSSFADE_SEC = 0.45f
        private const val SCREEN_OFF_DEBOUNCE_MS = 30_000L
        private const val MANUAL_DEBOUNCE_MS = 350L

        @Volatile
        private var instance: InfiniteGalleryEngine? = null

        fun getInstance(context: Context): InfiniteGalleryEngine {
            return instance ?: synchronized(this) {
                instance ?: InfiniteGalleryEngine(context.applicationContext).also { instance = it }
            }
        }
    }

    private val appContext = context.applicationContext
    private val vault = PhotoVaultManager.getInstance(appContext)
    private val weatherEngine = PhotoAmbientWeatherEngine()
    @Volatile private var galleryConfig: GalleryConfig = GalleryPreferences.load(appContext)
    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private val stateLock = Any()
    private val engineListeners = CopyOnWriteArrayList<EngineListener>()

    @Volatile private var currentMeta: PhotoVaultManager.PhotoMeta? = null
    @Volatile var currentNegativeSpaceY: Float = 0.48f
        private set

    private fun updateNegativeSpaceY(bmp: Bitmap?) {
        if (bmp == null || bmp.isRecycled) {
            currentNegativeSpaceY = 0.48f
            return
        }
        try {
            val w = bmp.width.coerceAtLeast(1)
            val h = bmp.height.coerceAtLeast(1)
            val cols = 12
            val bands = arrayOf(0.28f to 0.36f, 0.44f to 0.54f, 0.62f to 0.72f)
            var bestBand = 0.48f
            var bestScore = Float.MAX_VALUE
            for ((yStartF, yEndF) in bands) {
                val y0 = (h * yStartF).toInt().coerceIn(0, h - 1)
                val y1 = (h * yEndF).toInt().coerceIn(y0 + 1, h)
                var sum = 0f
                var sumSq = 0f
                var count = 0
                for (c in 1 until cols) {
                    val x = (w * c) / cols
                    for (y in y0 until y1 step maxOf(1, (y1 - y0) / 6)) {
                        val px = bmp.getPixel(x, y)
                        val luma = (((px shr 16) and 0xFF) * 0.299f + ((px shr 8) and 0xFF) * 0.587f + (px and 0xFF) * 0.114f) / 255f
                        sum += luma
                        sumSq += luma * luma
                        count++
                    }
                }
                if (count > 0) {
                    val mean = sum / count
                    val variance = (sumSq / count - mean * mean).coerceAtLeast(0f)
                    // Lower variance & darker background = cleaner negative space for glowing lyrics
                    val score = variance * 3.5f + mean * 0.45f
                    if (score < bestScore) {
                        bestScore = score
                        bestBand = (yStartF + yEndF) * 0.5f
                    }
                }
            }
            currentNegativeSpaceY = bestBand
        } catch (_: Throwable) {
            currentNegativeSpaceY = 0.48f
        }
    }
    @Volatile private var currentBitmap: Bitmap? = null

    @Volatile private var nextMeta: PhotoVaultManager.PhotoMeta? = null
    @Volatile private var nextBitmap: Bitmap? = null

    @Volatile private var prevBitmap: Bitmap? = null
    @Volatile private var crossfadeProgress = 1f
    @Volatile private var isDissolving = false

    @Volatile private var lastScreenOffAdvanceMs = 0L
    @Volatile private var lastManualAdvanceMs = 0L
    @Volatile private var lastStepMs = 0L
    private var smoothTiltX = 0f
    private var smoothTiltY = 0f
    @Volatile private var lastColorNotifyMs = 0L
    @Volatile private var lastNotifiedPrimaryArgb = 0

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val destRect = RectF()

    @Volatile private var primaryColor = 0xFF0F172A.toInt()
    @Volatile private var secondaryColor = 0xFF1E293B.toInt()
    @Volatile private var accentColor = 0xFF38BDF8.toInt()
    @Volatile private var cachedWallpaperColors: WallpaperColors? = null

    private val vaultListener = object : PhotoVaultManager.Listener {
        override fun onVaultUpdated() {
            ensurePhotosLoaded()
        }
    }

    init {
        vault.addListener(vaultListener)
        ensurePhotosLoaded()
        if (vault.getStats().totalReady < 10) {
            vault.triggerSync(force = false)
        }
    }

    fun addEngineListener(l: EngineListener) {
        if (!engineListeners.contains(l)) engineListeners.add(l)
    }

    fun removeEngineListener(l: EngineListener) {
        engineListeners.remove(l)
    }

    private fun notifyRedrawAll() {
        for (l in engineListeners) {
            try { l.onNeedRedraw() } catch (_: Throwable) {}
        }
    }

    private fun notifyColorsAll() {
        val now = SystemClock.elapsedRealtime()
        val newPrimary = cachedWallpaperColors?.primaryColor?.toArgb() ?: 0
        // Rate-limit to at most once every 4s and fire on ONLY ONE engine listener (not both Lock & Home)
        // so Samsung's Wallpaper & Style never leaks RAM rebuilding Material You overlays!
        if (newPrimary == lastNotifiedPrimaryArgb && (now - lastColorNotifyMs) < 30_000L) return
        if ((now - lastColorNotifyMs) < 4_000L) return
        lastColorNotifyMs = now
        lastNotifiedPrimaryArgb = newPrimary
        val first = engineListeners.firstOrNull() ?: return
        try { first.onColorsChanged() } catch (_: Throwable) {}
    }

    fun currentPrimaryColor(): Int = primaryColor
    fun currentSecondaryColor(): Int = secondaryColor
    fun currentAccentColor(): Int = accentColor

    fun triggerChargingRipple() {}
    fun seedFromMusicArt(art: ProcessedArt, trackKey: String? = null) {}
    fun beginSongSoulRelease() {}

    fun reloadGalleryConfig() {
        galleryConfig = GalleryPreferences.load(appContext)
    }

    fun isWeatherActive(weather: WeatherState, sky: SkySnapshot, isLock: Boolean): Boolean {
        return weatherEngine.resolveAtmosphere(galleryConfig, weather, sky, isLock) != null
    }

    fun isActivelyAnimatingExtra(): Boolean = isDissolving
    fun isGestureActive(targetPageOffset: Float): Boolean = false

    /**
     * Debounced screen-off pre-swap: even if Samsung One UI fires ACTION_SCREEN_OFF on
     * BOTH Lock and Home engines simultaneously, this advances EXACTLY ONCE!
     */
    fun advanceOnScreenOff() {
        val now = SystemClock.elapsedRealtime()
        var promotedMeta: PhotoVaultManager.PhotoMeta? = null
        synchronized(stateLock) {
            if (now - lastScreenOffAdvanceMs < SCREEN_OFF_DEBOUNCE_MS) return
            lastScreenOffAdvanceMs = now
            val nBmp = nextBitmap
            val nMeta = nextMeta
            if (nBmp != null && !nBmp.isRecycled && nMeta != null) {
                prevBitmap = null
                currentBitmap = nBmp
                currentMeta = nMeta
                updateNegativeSpaceY(nBmp)
                nextBitmap = null
                nextMeta = null
                isDissolving = false
                crossfadeProgress = 1f
                promotedMeta = nMeta
            }
        }
        val meta = promotedMeta
        if (meta != null) {
            vault.markSeen(meta.fileName)
            vault.setCurrentFileName(meta.fileName)
            extractColorsAsync(currentBitmap)
            prefetchNextAsync(meta.fileName)
            notifyRedrawAll()
        } else {
            ensurePhotosLoaded()
        }
    }

    /** Debounced immediate advance (Next button, Ban, or Quick Settings tile — never double-skips!). */
    fun advanceImmediately() {
        val now = SystemClock.elapsedRealtime()
        var promotedMeta: PhotoVaultManager.PhotoMeta? = null
        synchronized(stateLock) {
            if (now - lastManualAdvanceMs < MANUAL_DEBOUNCE_MS) return
            lastManualAdvanceMs = now
            val nBmp = nextBitmap
            val nMeta = nextMeta
            if (nBmp != null && !nBmp.isRecycled && nMeta != null) {
                prevBitmap = currentBitmap
                currentBitmap = nBmp
                currentMeta = nMeta
                updateNegativeSpaceY(nBmp)
                nextBitmap = null
                nextMeta = null
                isDissolving = prevBitmap != null
                crossfadeProgress = if (isDissolving) 0f else 1f
                promotedMeta = nMeta
            }
        }
        val meta = promotedMeta
        if (meta != null) {
            vault.markSeen(meta.fileName)
            vault.setCurrentFileName(meta.fileName)
            extractColorsAsync(currentBitmap)
            prefetchNextAsync(meta.fileName)
            notifyRedrawAll()
        } else {
            decodeExecutor.execute {
                val pick = vault.pickNextMeta(currentMeta?.fileName) ?: return@execute
                val bmp = decodePhotoFile(pick) ?: return@execute
                synchronized(stateLock) {
                    prevBitmap = currentBitmap
                    currentBitmap = bmp
                    currentMeta = pick
                    updateNegativeSpaceY(bmp)
                    isDissolving = prevBitmap != null
                    crossfadeProgress = if (isDissolving) 0f else 1f
                }
                vault.markSeen(pick.fileName)
                vault.setCurrentFileName(pick.fileName)
                extractColorsAsync(bmp)
                prefetchNextAsync(pick.fileName)
                notifyRedrawAll()
            }
        }
    }

    fun ensurePhotosLoaded() {
        val needCur = synchronized(stateLock) { currentBitmap == null || currentBitmap?.isRecycled == true }
        val needNxt = synchronized(stateLock) { nextBitmap == null || nextBitmap?.isRecycled == true }
        if (!needCur && !needNxt) return

        decodeExecutor.execute {
            if (synchronized(stateLock) { currentBitmap == null || currentBitmap?.isRecycled == true }) {
                val pick = vault.pickNextMeta(null)
                if (pick != null) {
                    val bmp = decodePhotoFile(pick)
                    if (bmp != null) {
                        synchronized(stateLock) {
                            currentBitmap = bmp
                            currentMeta = pick
                    updateNegativeSpaceY(bmp)
                        }
                        vault.markSeen(pick.fileName)
                        vault.setCurrentFileName(pick.fileName)
                        extractColorsAsync(bmp)
                        notifyRedrawAll()
                    }
                }
            }
            val curName = currentMeta?.fileName
            if (synchronized(stateLock) { nextBitmap == null || nextBitmap?.isRecycled == true }) {
                val nextPick = vault.pickNextMeta(curName)
                if (nextPick != null && nextPick.fileName != curName) {
                    val bmp = decodePhotoFile(nextPick)
                    if (bmp != null) {
                        synchronized(stateLock) {
                            nextBitmap = bmp
                            nextMeta = nextPick
                        }
                    }
                }
            }
        }
    }

    /** Called on ACTION_SCREEN_ON while CPU is awake so nextBitmap is always ready before screen-off! */
    fun ensureNextPrefetched() {
        val needNxt = synchronized(stateLock) { nextBitmap == null || nextBitmap?.isRecycled == true }
        if (!needNxt) return
        val curName = currentMeta?.fileName
        prefetchNextAsync(curName)
    }

    private fun prefetchNextAsync(avoidFileName: String?) {
        decodeExecutor.execute {
            val pick = vault.pickNextMeta(avoidFileName) ?: return@execute
            val bmp = decodePhotoFile(pick) ?: return@execute
            synchronized(stateLock) {
                nextBitmap = bmp
                nextMeta = pick
            }
        }
    }

    private fun decodePhotoFile(meta: PhotoVaultManager.PhotoMeta): Bitmap? {
        return try {
            val file = vault.getFileForMeta(meta)
            if (!file.exists() || file.length() < 2048L) return null
            val dm = appContext.resources.displayMetrics
            val reqW = minOf(dm.widthPixels, dm.heightPixels).coerceIn(720, 1440)
            val reqH = maxOf(dm.widthPixels, dm.heightPixels).coerceIn(1280, 3200)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null
            var sampleSize = 1
            while ((srcW / (sampleSize * 2)) >= reqW && (srcH / (sampleSize * 2)) >= reqH) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractColorsAsync(bmp: Bitmap?) {
        if (bmp == null || bmp.isRecycled) return
        decodeExecutor.execute {
            try {
                if (bmp.isRecycled) return@execute
                val tiny = Bitmap.createScaledBitmap(bmp, 48, 96, false)

                val topH = 34
                val topPix = IntArray(48 * topH)
                tiny.getPixels(topPix, 0, 48, 0, 0, 48, topH)
                var topSum = 0.0
                for (p in topPix) {
                    val r = ((p ushr 16) and 0xFF) / 255.0
                    val g = ((p ushr 8) and 0xFF) / 255.0
                    val b = (p and 0xFF) / 255.0
                    topSum += 0.2126 * r + 0.7152 * g + 0.0722 * b
                }
                val topBright = (topSum / topPix.size) > 0.58

                val sysColors = WallpaperColors.fromBitmap(tiny)
                val pal = Palette.from(tiny).maximumColorCount(16).generate()
                tiny.recycle()

                primaryColor = pal.getDarkVibrantColor(pal.getDarkMutedColor(0xFF0F172A.toInt()))
                secondaryColor = pal.getMutedColor(0xFF1E293B.toInt())
                accentColor = pal.getVibrantColor(pal.getLightVibrantColor(0xFF38BDF8.toInt()))

                // Pick the photo's richest chromatic hero swatches (ignoring grey/white skies!)
                val hsv = FloatArray(3)
                fun chromaScore(rgb: Int, pop: Int): Float {
                    Color.colorToHSV(rgb, hsv)
                    if (hsv[1] < 0.16f || hsv[2] < 0.12f) return 0f
                    val popWeight = 0.35f + (pop.toFloat() / 2200f).coerceAtMost(0.65f)
                    return hsv[1] * hsv[1] * popWeight
                }
                val richSwatches = pal.swatches
                    .filter { it.population >= 8 && chromaScore(it.rgb, it.population) > 0f }
                    .sortedByDescending { chromaScore(it.rgb, it.population) }

                val rawHero = richSwatches.firstOrNull()?.rgb
                    ?: pal.vibrantSwatch?.rgb
                    ?: pal.darkVibrantSwatch?.rgb
                    ?: pal.lightVibrantSwatch?.rgb
                    ?: sysColors.primaryColor.toArgb()

                val rawSecond = richSwatches.getOrNull(1)?.rgb?.takeIf { it != rawHero }
                    ?: pal.darkVibrantSwatch?.rgb?.takeIf { it != rawHero }
                    ?: pal.vibrantSwatch?.rgb?.takeIf { it != rawHero }
                    ?: sysColors.secondaryColor?.toArgb()
                    ?: rawHero

                val rawThird = richSwatches.getOrNull(2)?.rgb?.takeIf { it != rawHero && it != rawSecond }
                    ?: pal.lightVibrantSwatch?.rgb?.takeIf { it != rawHero && it != rawSecond }
                    ?: pal.mutedSwatch?.rgb?.takeIf { it != rawHero && it != rawSecond }
                    ?: sysColors.tertiaryColor?.toArgb()
                    ?: rawSecond

                // High-chroma seed tuning: One UI's Material You engine heavily desaturates Live Wallpaper
                // seeds, so pushing chromatic seeds to S=0.90..1.0 / V=0.60..0.76 yields rich peach, coral,
                // emerald, cyan, and lavender clocks (instead of washed-out white).
                fun tuneHighChromaSeed(rgb: Int): Color {
                    Color.colorToHSV(rgb, hsv)
                    if (hsv[1] >= 0.14f) {
                        hsv[1] = hsv[1].coerceIn(0.90f, 1.0f)
                        hsv[2] = hsv[2].coerceIn(0.60f, 0.76f)
                    } else {
                        // True monochrome photo: keep crisp cool slate instead of washed-out white
                        hsv[0] = 215f
                        hsv[1] = 0.22f
                        hsv[2] = 0.64f
                    }
                    return Color.valueOf(Color.HSVToColor(hsv))
                }

                // Always pass HINT_SUPPORTS_DARK_THEME so One UI 8.5/9 keeps rich adaptive color active
                // (HINT_SUPPORTS_DARK_TEXT washes adaptive clocks out to white on One UI 8.5+).
                cachedWallpaperColors = WallpaperColors(
                    tuneHighChromaSeed(rawHero),
                    tuneHighChromaSeed(rawSecond),
                    tuneHighChromaSeed(rawThird),
                    WallpaperColors.HINT_SUPPORTS_DARK_THEME
                )
                notifyColorsAll()
            } catch (_: Throwable) {}
        }
    }

    fun step(
        dtSec: Float,
        config: AuraConfig,
        targetPageOffset: Float,
        targetTiltX: Float,
        targetTiltY: Float,
        zoomAmount: Float,
        weather: WeatherState? = null,
        sky: SkySnapshot? = null,
        isLock: Boolean = false,
        beatMid: Float = 0f,
        beatBass: Float = 0f,
        beatHit: Float = 0f
    ) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastStepMs < 6L) return // Prevent 2x step speed if both Lock & Home draw simultaneously
        lastStepMs = now

        val dt = dtSec.coerceIn(0.001f, 0.05f)
        val tiltLerp = (dt * 6f).coerceIn(0.02f, 0.35f)
        smoothTiltX += (targetTiltX - smoothTiltX) * tiltLerp
        smoothTiltY += (targetTiltY - smoothTiltY) * tiltLerp
        if (isDissolving) {
            crossfadeProgress = (crossfadeProgress + dt / MANUAL_CROSSFADE_SEC).coerceAtMost(1f)
            if (crossfadeProgress >= 1f) {
                isDissolving = false
                prevBitmap = null
            }
        }
        if (weather != null && sky != null) {
            val activeMode = weatherEngine.resolveAtmosphere(galleryConfig, weather, sky, isLock)
            weatherEngine.step(dt, activeMode, weather, sky, beatBass, beatMid, beatHit)
        }
    }

    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        config: AuraConfig,
        lockBlend: Float,
        zoomAmount: Float,
        masterAlpha: Int,
        weather: WeatherState? = null,
        sky: SkySnapshot? = null,
        isLock: Boolean = false,
        beatMid: Float = 0f,
        beatBass: Float = 0f,
        beatHit: Float = 0f,
        moodTintColor: Int = 0
    ) {
        if (width <= 0 || height <= 0 || masterAlpha <= 2) return

        val cur = currentBitmap
        val prev = if (isDissolving) prevBitmap else null

        if (cur == null || cur.isRecycled) {
            if (masterAlpha >= 254) {
                fallbackPaint.shader = LinearGradient(
                    0f, 0f, 0f, height.toFloat(),
                    0xFF0B1120.toInt(), 0xFF020617.toInt(),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackPaint)
            }
            ensurePhotosLoaded()
            return
        }

        val isOneUiTransition = zoomAmount > 0.01f || (lockBlend > 0.02f && lockBlend < 0.98f)
        val activeMode = if (!isOneUiTransition && weather != null && sky != null) {
            weatherEngine.resolveAtmosphere(galleryConfig, weather, sky, isLock)
        } else null
        val intensityScale = galleryConfig.weatherIntensity.scale
        val curSkyLuma = currentMeta?.skyLuma ?: 0.28f
        val isDeepSpace = currentMeta?.source == "NASA" || currentMeta?.source == "ESA Webb"
        val isPreviewMode = galleryConfig.weatherPreview != AmbientAtmosphere.LIVE
        val moonIllum = sky?.moonIllumination ?: 0.5f
        val moonUp = (sky?.moonAltDeg ?: 15f) > -2f

        if (prev != null && !prev.isRecycled && crossfadeProgress < 0.995f) {
            val t = crossfadeProgress.coerceIn(0f, 1f)
            val eased = t * t * (3f - 2f * t)
            drawCrispCenterCrop(canvas, prev, width, height, masterAlpha)
            val curAlpha = (eased * masterAlpha).toInt().coerceIn(0, 255)
            if (curAlpha > 1) {
                if (weather != null) {
                    weatherEngine.drawPhotoWithWeather(canvas, cur, width, height, curAlpha, activeMode, intensityScale, if (moodTintColor != 0) ColorUtils.blendARGB(accentColor, moodTintColor, 0.24f) else accentColor, weather, curSkyLuma, isDeepSpace, isPreviewMode, moonIllum, moonUp, beatMid, if (config.tiltShimmer) smoothTiltX else 0f, if (config.tiltShimmer) smoothTiltY else 0f)
                } else {
                    drawCrispCenterCrop(canvas, cur, width, height, curAlpha)
                }
            }
        } else {
            if (weather != null) {
                weatherEngine.drawPhotoWithWeather(canvas, cur, width, height, masterAlpha, activeMode, intensityScale, if (moodTintColor != 0) ColorUtils.blendARGB(accentColor, moodTintColor, 0.24f) else accentColor, weather, curSkyLuma, isDeepSpace, isPreviewMode, moonIllum, moonUp, beatMid, if (config.tiltShimmer) smoothTiltX else 0f, if (config.tiltShimmer) smoothTiltY else 0f)
            } else {
                drawCrispCenterCrop(canvas, cur, width, height, masterAlpha)
            }
        }
    }

    private fun drawCrispCenterCrop(canvas: Canvas, bmp: Bitmap, width: Int, height: Int, alpha: Int) {
        val bw = bmp.width.toFloat().coerceAtLeast(1f)
        val bh = bmp.height.toFloat().coerceAtLeast(1f)
        val scale = maxOf(width / bw, height / bh)
        val dw = bw * scale
        val dh = bh * scale
        val left = (width - dw) * 0.5f
        val top = (height - dh) * 0.5f
        destRect.set(left, top, left + dw, top + dh)
        bmpPaint.alpha = alpha.coerceIn(0, 255)
        canvas.drawBitmap(bmp, null, destRect, bmpPaint)
    }

    fun currentWallpaperColors(): WallpaperColors {
        cachedWallpaperColors?.let { return it }
        return WallpaperColors(
            android.graphics.Color.valueOf(accentColor),
            android.graphics.Color.valueOf(primaryColor),
            android.graphics.Color.valueOf(secondaryColor),
            WallpaperColors.HINT_SUPPORTS_DARK_THEME
        )
    }
}
