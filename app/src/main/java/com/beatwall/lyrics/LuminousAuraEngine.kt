package com.beatwall.lyrics

import android.app.WallpaperColors
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * BeatWall v18.2 — Living Aura (Zero-Clip, Zero-Jerk, Pure-Color Blurred Canvas Engine)
 *
 * Uses the exact same pure, rich, deep-shadow optical look as BeatWall's Music Wallpaper
 * (without muddying flipped overlays), with:
 *   1. Exact rotated bounding-box scaling — mathematically impossible to expose black corners or edges.
 *   2. Persistent per-canvas motion phase handoff — 0.00 px jump when crossfade completes.
 *   3. Ready-gated smooth crossfade — always begins at 0.000f once decoded and glides at smooth native fps.
 *   4. Balanced 1:1 color-diverse rotation between Living Music Memory, User Photos, and 24 Painterly Moods.
 */
class LuminousAuraEngine(context: Context) {

    companion object {
        private const val DWELL_DURATION_SEC = 18.0f
        private const val CROSSFADE_SEC = 3.2f
        private const val MAX_ROT_DEG = 5.5f
    }

    private val vault = AuraCanvasVault.getInstance(context)

    // Interleaved non-repeating queues so music echoes never bunch 10 warm covers in a row
    private val personalQueue = ArrayDeque<String>() // music_* and user_*
    private val painterlyQueue = ArrayDeque<String>() // p_*
    private val knownKeys = HashSet<String>()
    private var preferPersonalNext = true

    private var currentKey: String? = null
    private var nextKey: String? = null

    // Persistent motion phase offsets — transferred on handoff so ZERO pixels jump!
    private var curPhaseOffset = 0f
    private var nxtPhaseOffset = 2.1f

    // Clean decoupled transition state machine
    private var dwellElapsed = 0f
    private var wantsCrossfade = false
    private var crossfadeProgress = 0f
    private var totalTime = 0f

    private var smoothPageOffset = 0f
    private var lastShuffleSeed = Int.MIN_VALUE
    private var chargeRippleProgress = 0f
    private var chargeRippleActive = false

    // Reusable drawing objects (zero per-frame allocations)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val drawRect = RectF()

    // Cached dynamic colors (updated gently from active canvas or playing song)
    private var primaryColor = 0xFFFA6846.toInt()
    private var secondaryColor = 0xFF4323A8.toInt()
    private var accentColor = 0xFFFFBA96.toInt()

    fun currentPrimaryColor(): Int = primaryColor
    fun currentSecondaryColor(): Int = secondaryColor
    fun currentAccentColor(): Int = accentColor

    fun triggerChargingRipple() {
        chargeRippleActive = true
        chargeRippleProgress = 0f
    }

    /** Automatically saves every played song's blurred backdrop into Aura's Living Music Memory. */
    fun seedFromMusicArt(art: ProcessedArt, trackKey: String? = null) {
        primaryColor = art.primaryGlowColor
        secondaryColor = art.secondaryGlowColor
        accentColor = art.lyricAccentColor
        vault.saveFromMusicArt(trackKey, art)
    }

    /** Smoothly glides into the newly echoed song mood or next fresh mood when music stops. */
    fun beginSongSoulRelease() {
        val all = vault.allKeys()
        if (all.isEmpty()) return
        val recentMusic = vault.lastSavedMusicKey()?.takeIf { it in all && it != currentKey }
        val chosen = recentMusic ?: pickNextKey(all, currentKey)
        if (chosen != null && chosen != currentKey) {
            nextKey = chosen
            vault.prefetch(chosen)
            if (!wantsCrossfade) {
                wantsCrossfade = true
                crossfadeProgress = 0f
            }
        }
    }

    fun nudgeFreshOnUnlock() {
        if (currentKey != null && !wantsCrossfade) {
            wantsCrossfade = true
            crossfadeProgress = 0f
            nextKey?.let { vault.prefetch(it) }
        }
    }

    fun isActivelyAnimatingExtra(): Boolean {
        return chargeRippleActive || (wantsCrossfade && crossfadeProgress > 0f)
    }

    fun isGestureActive(targetPageOffset: Float): Boolean {
        return abs(targetPageOffset - smoothPageOffset) > 0.006f
    }

    private fun shuffleInPlace(list: MutableList<String>) {
        for (i in list.size - 1 downTo 1) {
            val j = Random.nextInt(i + 1)
            val t = list[i]; list[i] = list[j]; list[j] = t
        }
    }

    private fun pickNextKey(all: List<String>, avoid: String?): String? {
        if (all.isEmpty()) return null
        if (all.size == 1) return all[0]

        val allSet = all.toHashSet()
        personalQueue.removeAll { it !in allSet }
        painterlyQueue.removeAll { it !in allSet }
        knownKeys.retainAll(allSet)

        // Add newly discovered files into their respective queues
        val newlyAdded = all.filter { it !in knownKeys }
        if (newlyAdded.isNotEmpty()) {
            val newPersonal = newlyAdded.filter { it.startsWith("music_") || it.startsWith("user_") }.toMutableList()
            val newPainterly = newlyAdded.filter { !it.startsWith("music_") && !it.startsWith("user_") }.toMutableList()
            shuffleInPlace(newPersonal)
            shuffleInPlace(newPainterly)
            for (k in newPersonal) {
                knownKeys.add(k)
                personalQueue.addFirst(k)
            }
            for (k in newPainterly) {
                knownKeys.add(k)
                painterlyQueue.addLast(k)
            }
        }

        // Refill whichever pool is empty
        val allPersonal = all.filter { it.startsWith("music_") || it.startsWith("user_") }
        val allPainterly = all.filter { !it.startsWith("music_") && !it.startsWith("user_") }

        if (personalQueue.isEmpty() && allPersonal.isNotEmpty()) {
            val copy = allPersonal.toMutableList()
            shuffleInPlace(copy)
            for (k in copy) personalQueue.addLast(k)
        }
        if (painterlyQueue.isEmpty() && allPainterly.isNotEmpty()) {
            val copy = allPainterly.toMutableList()
            shuffleInPlace(copy)
            for (k in copy) painterlyQueue.addLast(k)
        }

        // Alternate 1:1 between personal (music/photos) and vibrant painterly moods for rich color variety!
        val primaryQ = if (preferPersonalNext && personalQueue.isNotEmpty()) personalQueue
        else if (painterlyQueue.isNotEmpty()) painterlyQueue
        else personalQueue
        preferPersonalNext = !preferPersonalNext

        if (primaryQ.isEmpty()) return all.firstOrNull { it != avoid } ?: all[0]
        val first = primaryQ.removeFirst()
        return if (first == avoid && primaryQ.isNotEmpty()) {
            primaryQ.addLast(first)
            primaryQ.removeFirst()
        } else {
            first
        }
    }

    fun step(
        dtSec: Float,
        config: AuraConfig,
        targetPageOffset: Float,
        targetTiltX: Float,
        targetTiltY: Float,
        zoomAmount: Float
    ) {
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        totalTime += dt

        val pageBlend = 1f - exp(-dt * 9.5f)
        smoothPageOffset += (targetPageOffset - smoothPageOffset) * pageBlend

        if (chargeRippleActive) {
            chargeRippleProgress += dt / 2.2f
            if (chargeRippleProgress >= 1f) {
                chargeRippleActive = false
                chargeRippleProgress = 0f
            }
        }

        // Quick Settings tile tap -> smoothly dissolve into next mood
        if (lastShuffleSeed != config.paletteShuffleSeed) {
            if (lastShuffleSeed != Int.MIN_VALUE && currentKey != null && !wantsCrossfade) {
                wantsCrossfade = true
                crossfadeProgress = 0f
            }
            lastShuffleSeed = config.paletteShuffleSeed
        }

        val all = vault.allKeys()
        if (all.isEmpty()) return

        if (currentKey == null) {
            currentKey = pickNextKey(all, null)
            nextKey = pickNextKey(all, currentKey)
            currentKey?.let { vault.prefetch(it) }
            nextKey?.let { vault.prefetch(it) }
            dwellElapsed = 0f
            wantsCrossfade = false
            crossfadeProgress = 0f
            return
        }

        if (nextKey == null || (nextKey == currentKey && all.size > 1)) {
            nextKey = pickNextKey(all, currentKey)
        }

        if (!wantsCrossfade) {
            dwellElapsed += dt
            // Prefetch next tiny 256x512 canvas well ahead of crossfade
            if (dwellElapsed >= DWELL_DURATION_SEC - 3.0f) {
                nextKey?.let { vault.prefetch(it) }
            }
            if (dwellElapsed >= DWELL_DURATION_SEC && nextKey != null && nextKey != currentKey) {
                wantsCrossfade = true
                crossfadeProgress = 0f
                nextKey?.let { vault.prefetch(it) }
            }
        } else {
            val nxt = nextKey
            if (nxt == null || nxt == currentKey) {
                wantsCrossfade = false
                crossfadeProgress = 0f
                dwellElapsed = 0f
                return
            }
            // Wait until nxtBmp is decoded in RAM before advancing progress (eliminates mid-fade pop-in!)
            val readyBmp = vault.getCanvas(nxt)
            if (readyBmp != null && !readyBmp.isRecycled) {
                crossfadeProgress = (crossfadeProgress + dt / CROSSFADE_SEC).coerceAtMost(1f)
                if (crossfadeProgress >= 1f) {
                    // Seamless 0.00-px handoff: transfer incoming canvas's exact phase offset to current!
                    currentKey = nxt
                    curPhaseOffset = nxtPhaseOffset
                    nxtPhaseOffset = (curPhaseOffset + 2.1f) % 62.8318f
                    nextKey = pickNextKey(all, currentKey)
                    dwellElapsed = 0f
                    wantsCrossfade = false
                    crossfadeProgress = 0f
                }
            }
        }
    }

    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        config: AuraConfig,
        lockBlend: Float,
        zoomAmount: Float,
        masterAlpha: Int
    ) {
        if (width <= 0 || height <= 0 || masterAlpha <= 2) return
        val alphaF = (masterAlpha / 255f).coerceIn(0f, 1f)
        val nightDim = computeNightDim(config)
        val effAlpha = (alphaF * (1f - nightDim * 0.14f)).coerceIn(0f, 1f)

        if (masterAlpha >= 254) {
            canvas.drawColor(0xFF0A0614.toInt())
        }

        val curBmp = currentKey?.let { vault.getCanvas(it) }
        val nxtBmp = if (wantsCrossfade && nextKey != null && nextKey != currentKey) {
            nextKey?.let { vault.getCanvas(it) }
        } else {
            null
        }

        val tRaw = if (wantsCrossfade && nxtBmp != null) crossfadeProgress.coerceIn(0f, 1f) else 0f
        // Quintic smootherstep for buttery zero-acceleration dissolve
        val blend = tRaw * tRaw * tRaw * (10f - 15f * tRaw + 6f * tRaw * tRaw)

        // Subtle Lock <-> Home scale breath (zero zoom-dimming)
        val lockScale = 1f + lockBlend.coerceIn(0f, 1f) * 0.045f
        val lockShiftY = -lockBlend.coerceIn(0f, 1f) * height * 0.015f

        val baseAlpha255 = (effAlpha * 255f).toInt().coerceIn(0, 255)

        // 1. Outgoing / Current blurred canvas stays 100% opaque underneath (zero brightness dip)
        if (curBmp != null && !curBmp.isRecycled && baseAlpha255 > 1) {
            drawLivingBlurredCanvas(canvas, curBmp, width, height, totalTime + curPhaseOffset, lockScale, lockShiftY, baseAlpha255)
        }

        // 2. Incoming blurred canvas glides 0% -> 100% seamlessly on top with its own persistent phase
        if (nxtBmp != null && !nxtBmp.isRecycled && blend > 0.002f) {
            val nxtAlpha255 = (blend * effAlpha * 255f).toInt().coerceIn(0, 255)
            if (nxtAlpha255 > 1) {
                drawLivingBlurredCanvas(canvas, nxtBmp, width, height, totalTime + nxtPhaseOffset, lockScale, lockShiftY, nxtAlpha255)
            }
        }

        // 3. Gentle charging harmonic light wave
        if (chargeRippleActive) {
            val maxR = maxOf(width, height) * 0.65f
            val r = chargeRippleProgress * maxR
            ripplePaint.color = accentColor
            ripplePaint.strokeWidth = 4f + (1f - chargeRippleProgress) * 6f
            ripplePaint.alpha = (sin(chargeRippleProgress * PI.toFloat()) * alphaF * 135f).toInt().coerceIn(0, 255)
            canvas.drawCircle(width * 0.5f, height * 0.5f, r, ripplePaint)
        }
    }

    /**
     * Pure Single-Layer Breathing Blurred Canvas with Exact Rotated Bounding-Box Coverage:
     * Mathematically guarantees every corner of the screen stays well inside the bitmap at
     * maximum rotation, maximum drift, and maximum home-page parallax — zero black triangles ever,
     * and pure jewel-toned colors with zero brown muddying!
     */
    private fun drawLivingBlurredCanvas(
        canvas: Canvas,
        bmp: Bitmap,
        width: Int,
        height: Int,
        t: Float,
        lockScale: Float,
        lockShiftY: Float,
        alpha255: Int
    ) {
        val bw = bmp.width.toFloat().coerceAtLeast(1f)
        val bh = bmp.height.toFloat().coerceAtLeast(1f)

        // Exact minimum scale to fully cover WxH under +/-6.5 deg rotation + max drift + page swipe
        val maxRad = 0.1134464f // 6.5 degrees in radians
        val cosA = cos(maxRad)
        val sinA = sin(maxRad)
        val reqW = width * cosA + height * sinA + width * 0.18f
        val reqH = height * cosA + width * sinA + height * 0.16f
        val baseCover = maxOf(reqW / bw, reqH / bh) * lockScale

        // Breath stays >= 1.0 so scale NEVER shrinks below exact bounding coverage!
        val breath = 1.0f + 0.055f * (0.5f + 0.5f * sin(t * 0.55f))
        val halfW = (bw * baseCover * breath) * 0.5f
        val halfH = (bh * baseCover * breath) * 0.5f

        val cx = width * 0.5f + sin(t * 0.38f) * width * 0.045f + smoothPageOffset * width * 0.032f
        val cy = height * 0.5f + cos(t * 0.31f) * height * 0.035f + lockShiftY
        val rotDeg = sin(t * 0.27f) * MAX_ROT_DEG

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(rotDeg)
        drawRect.set(-halfW, -halfH, halfW, halfH)
        bmpPaint.alpha = alpha255
        canvas.drawBitmap(bmp, null, drawRect, bmpPaint)
        canvas.restore()
    }

    fun currentWallpaperColors(): WallpaperColors {
        return WallpaperColors(
            Color.valueOf(accentColor),
            Color.valueOf(primaryColor),
            Color.valueOf(secondaryColor),
            WallpaperColors.HINT_SUPPORTS_DARK_THEME
        )
    }

    private fun computeNightDim(config: AuraConfig): Float {
        if (!config.circadianComfort) return 0f
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f
        return when {
            hour >= 22.5f || hour < 5.5f -> 0.55f
            hour in 20.5f..22.5f -> ((hour - 20.5f) / 2.0f) * 0.55f
            hour in 5.5f..7.0f -> (1f - (hour - 5.5f) / 1.5f) * 0.55f
            else -> 0f
        }
    }
}
