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
 * BeatWall v14.2 — Ananta 8K Living Observatory (Pure Butter Edition)
 *
 * Renders native portrait 1200x2400 ARGB_8888 OLED-graded masterpieces from NASA,
 * ESA/Webb, ESA/Hubble, and ESO in a serene, zero-snap, continuous inward cosmic glide:
 *   - Zero-snap continuous handoff: incoming plate runs on its exact clock (0..8.5s) and
 *     continues seamlessly from 8.5s when promoted (mathematically impossible to jump/snap)
 *   - True optical 8.5-second quintic S-curve dissolve (outgoing stays 100% opaque underneath,
 *     incoming fades 0% -> 100% on top -> zero brightness dip)
 *   - Gyroscope completely removed (rock-steady, zero sensor wakeups)
 *   - 120 Hz tactile depth restored: Lock <-> Home (lockBlend) & App <-> Home (smoothZoom)
 *     pure geometric 2-layer parallax (zero brightness flash)
 *   - Liquid-butter Cosmic <-> Music crossfade (zero black wash when masterAlpha < 254)
 *   - Hard 2-slot RAM ceiling + pre-baked OLED vignettes + VSync-locked 60/120 fps
 */
class CosmicLoopEngine(context: Context) {

    companion object {
        private const val SCENE_DURATION_SEC = 28.0f
        private const val CROSSFADE_SEC = 8.5f
        private const val MIN_ZOOM = 1.00f
        private const val MAX_ZOOM = 1.24f
        private const val STAR_COUNT = 54
    }

    private val assets = NasaCosmicAssetManager.getInstance(context)

    // Non-repeating Fisher-Yates shuffled deck of verified ready plate IDs
    private var deck = IntArray(0)
    private var deckPos = 0
    private var currentId = -1
    private var nextId = -1
    private var sceneElapsed = 0f
    private var totalTime = 0f
    private var lastShuffleSeed = -1
    private var chargeRipple = 0f

    // Smooth home-page swipe parallax (gyroscope removed per user request)
    private var smoothPage = 0f
    private var currentRotDir = 1f
    private var nextRotDir = -1f
    private var currentPanAngle = 0.5f
    private var nextPanAngle = 2.7f

    // Reusable drawing objects (zero per-frame allocations)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val drawRect = RectF()

    // Subtle twinkling foreground starlight (zero GC)
    private val starX = FloatArray(STAR_COUNT)
    private val starY = FloatArray(STAR_COUNT)
    private val starSize = FloatArray(STAR_COUNT)
    private val starPhase = FloatArray(STAR_COUNT)
    private val starDepth = FloatArray(STAR_COUNT)
    private val starColor = IntArray(STAR_COUNT)

    // Dynamic per-plate WallpaperColors
    private var accentColor = 0xFF7DD3FC.toInt()
    private var primaryColor = 0xFF1E3A8A.toInt()
    private var secondaryColor = 0xFF0F172A.toInt()
    private var songTintActive = false

    init {
        var seed = 0x7E1E5C0EL
        fun nextF(): Float {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return ((seed ushr 33).toInt() and 0x7FFFFFFF) / 2147483647.0f
        }
        val palette = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFFE0F2FE.toInt(), 0xFFFEF3C7.toInt(), 0xFFDDD6FE.toInt()
        )
        for (i in 0 until STAR_COUNT) {
            starX[i] = nextF()
            starY[i] = nextF()
            starSize[i] = 0.72f + nextF() * 1.38f
            starPhase[i] = nextF() * (2.0 * PI).toFloat()
            starDepth[i] = 0.45f + nextF() * 0.85f
            starColor[i] = palette[i % palette.size]
        }
        assets.ensureSyncedAsync()
    }

    fun seedFromMusicArt(art: ProcessedArt?) {
        if (art == null) return
        accentColor = art.lyricAccentColor
        primaryColor = art.primaryGlowColor
        secondaryColor = art.secondaryGlowColor
        songTintActive = true
    }

    fun beginSongSoulRelease() {
        songTintActive = false
        applyMetaColors(currentId)
    }

    private fun applyMetaColors(id: Int) {
        if (songTintActive) return
        val m = assets.getMeta(id) ?: return
        primaryColor = m.primaryColor
        secondaryColor = m.secondaryColor
        accentColor = m.accentColor
    }

    fun nudgeFreshOnUnlock() {
        val crossfadeStart = SCENE_DURATION_SEC - CROSSFADE_SEC
        if (sceneElapsed < crossfadeStart && currentId >= 0) {
            sceneElapsed = crossfadeStart
        }
        assets.ensureSyncedAsync()
    }

    fun triggerChargingRipple() {
        chargeRipple = 1.0f
    }

    fun isActivelyAnimatingExtra(): Boolean = chargeRipple > 0.01f

    fun isGestureActive(targetPageOffset: Float): Boolean {
        return abs(targetPageOffset - smoothPage) > 0.008f || chargeRipple > 0.01f
    }

    private fun rebuildShuffledDeck(ready: IntArray, avoidFirst: Int) {
        val copy = ready.copyOf()
        for (i in copy.size - 1 downTo 1) {
            val j = Random.nextInt(i + 1)
            val tmp = copy[i]
            copy[i] = copy[j]
            copy[j] = tmp
        }
        if (copy.size > 1 && copy[0] == avoidFirst) {
            val tmp = copy[0]
            copy[0] = copy[copy.size - 1]
            copy[copy.size - 1] = tmp
        }
        deck = copy
        deckPos = 0
    }

    private fun pickNextPlate(ready: IntArray, fromId: Int): Int {
        if (ready.isEmpty()) return -1
        if (ready.size == 1) return ready[0]

        if (fromId >= 0) {
            val pairId = assets.getMeta(fromId)?.nextPairId ?: -1
            if (pairId >= 0 && pairId != fromId && ready.contains(pairId)) {
                return pairId
            }
        }

        if (deck.isEmpty() || deckPos >= deck.size || deck.size < ready.size) {
            rebuildShuffledDeck(ready, fromId)
        }
        val candidate = deck[deckPos++]
        return if (candidate == fromId && deckPos < deck.size) {
            deck[deckPos++]
        } else {
            candidate
        }
    }

    fun step(
        dtSec: Float,
        config: AuraConfig,
        targetPageOffset: Float,
        rawTiltX: Float,
        rawTiltY: Float,
        smoothZoom: Float
    ) {
        val dt = dtSec.coerceIn(0.001f, 0.1f)
        totalTime += dt

        // Quick Settings tile tap -> smoothly dissolve immediately into next cosmic vista
        if (lastShuffleSeed != -1 && config.paletteShuffleSeed != lastShuffleSeed) {
            val crossfadeStart = SCENE_DURATION_SEC - CROSSFADE_SEC
            if (sceneElapsed < crossfadeStart) {
                sceneElapsed = crossfadeStart
            }
        }
        lastShuffleSeed = config.paletteShuffleSeed

        val ready = assets.readyIds()
        if (ready.isNotEmpty()) {
            if (currentId < 0) {
                currentId = pickNextPlate(ready, -1)
                nextId = pickNextPlate(ready, currentId)
                applyMetaColors(currentId)
                assets.prefetch(currentId)
                if (nextId >= 0) assets.prefetch(nextId)
                sceneElapsed = 0f
            } else {
                if (nextId < 0 || (nextId == currentId && ready.size > 1)) {
                    nextId = pickNextPlate(ready, currentId)
                }
                sceneElapsed += dt

                // Proactively decode upcoming plate well before the 8.5s dissolve begins
                if (sceneElapsed >= SCENE_DURATION_SEC - CROSSFADE_SEC - 3.5f && nextId >= 0) {
                    assets.prefetch(nextId)
                }

                // ZERO-SNAP HANDOFF: incoming plate was at exact clock (0 -> CROSSFADE_SEC),
                // so when promoted to currentId we continue from CROSSFADE_SEC (NOT 0f!)
                if (sceneElapsed >= SCENE_DURATION_SEC) {
                    val nextReady = (nextId >= 0 && assets.getPlate(nextId) != null)
                    if (nextReady && nextId != currentId) {
                        val overshoot = (sceneElapsed - SCENE_DURATION_SEC).coerceIn(0f, 0.5f)
                        currentId = nextId
                        nextId = pickNextPlate(ready, currentId)
                        applyMetaColors(currentId)
                        currentRotDir = nextRotDir
                        nextRotDir = -currentRotDir
                        currentPanAngle = nextPanAngle
                        nextPanAngle = (nextPanAngle + 2.1f) % (2.0 * PI).toFloat()
                        sceneElapsed = CROSSFADE_SEC + overshoot
                    } else {
                        sceneElapsed = SCENE_DURATION_SEC - 0.05f
                    }
                }
            }
        }

        if (chargeRipple > 0f) {
            chargeRipple = (chargeRipple - dt * 0.72f).coerceAtLeast(0f)
        }

        val pLerp = 1f - exp(-dt * 8.5f)
        smoothPage += (targetPageOffset - smoothPage) * pLerp
    }

    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        config: AuraConfig,
        lockBlend: Float,
        smoothZoom: Float,
        masterAlpha: Int
    ) {
        if (width <= 0 || height <= 0 || masterAlpha <= 2) return
        val alphaF = (masterAlpha / 255f).coerceIn(0f, 1f)
        val nightDim = computeCircadianDim(config)

        // Only fill solid OLED black when fully opaque (never wash over outgoing Music during crossfade!)
        if (masterAlpha >= 254) {
            canvas.drawColor(Color.BLACK)
        }

        val curBmp = if (currentId >= 0) assets.getPlate(currentId) else null
        val nxtBmp = if (nextId >= 0 && nextId != currentId) assets.getPlate(nextId) else null

        val crossfadeStart = SCENE_DURATION_SEC - CROSSFADE_SEC
        val blendRaw = if (sceneElapsed > crossfadeStart && nxtBmp != null) {
            ((sceneElapsed - crossfadeStart) / CROSSFADE_SEC).coerceIn(0f, 1f)
        } else {
            0f
        }
        // Silky quintic S-curve (zero sudden start/stop)
        val blend = blendRaw * blendRaw * blendRaw * (10f - 15f * blendRaw + 6f * blendRaw * blendRaw)

        // Tactile 120 Hz Lock <-> Home & App <-> Home pure geometric depth (zero brightness dimming!)
        val lockScale = 1f + lockBlend.coerceIn(0f, 1f) * 0.055f
        val appZoomScale = 1f + smoothZoom.coerceIn(0f, 1f) * 0.075f
        val interactiveScale = lockScale * appZoomScale
        val lockShiftY = -lockBlend.coerceIn(0f, 1f) * height * 0.022f

        val baseAlpha255 = (alphaF * nightDim * 255f).toInt().coerceIn(0, 255)

        // 1. Outgoing / Current portrait masterpiece stays FULL opacity underneath (zero brightness dip!)
        if (curBmp != null && !curBmp.isRecycled && baseAlpha255 > 1) {
            val curProgress = (sceneElapsed / SCENE_DURATION_SEC).coerceIn(0f, 1f)
            drawPortraitVista(
                canvas, curBmp, width, height,
                progress = curProgress,
                rotDir = currentRotDir,
                panAngle = currentPanAngle,
                interactiveScale = interactiveScale,
                lockShiftY = lockShiftY,
                alpha255 = baseAlpha255
            )
        }

        // 2. Incoming portrait masterpiece glides smoothly 0% -> 100% on top at its EXACT real clock!
        if (nxtBmp != null && !nxtBmp.isRecycled && blend > 0.002f) {
            val nxtAlpha = (blend * alphaF * nightDim * 255f).toInt().coerceIn(0, 255)
            if (nxtAlpha > 1) {
                val nxtElapsed = (sceneElapsed - crossfadeStart).coerceIn(0f, CROSSFADE_SEC)
                val nxtProgress = (nxtElapsed / SCENE_DURATION_SEC).coerceIn(0f, 1f)
                drawPortraitVista(
                    canvas, nxtBmp, width, height,
                    progress = nxtProgress,
                    rotDir = nextRotDir,
                    panAngle = nextPanAngle,
                    interactiveScale = interactiveScale,
                    lockShiftY = lockShiftY,
                    alpha255 = nxtAlpha
                )
            }
        }

        // 3. Delicate 2-layer twinkling foreground starlight (moves slightly deeper on Lock/App zoom!)
        drawSubtleStarlight(canvas, width, height, lockBlend, smoothZoom, alphaF * nightDim)

        // 4. Gentle charging harmonic light ring
        if (chargeRipple > 0.01f) {
            val maxR = maxOf(width, height) * 0.65f
            val r = (1f - chargeRipple) * maxR
            ripplePaint.color = accentColor
            ripplePaint.strokeWidth = 3.5f + chargeRipple * 6f
            ripplePaint.alpha = (chargeRipple * alphaF * 130f).toInt().coerceIn(0, 255)
            canvas.drawCircle(width * 0.5f, height * 0.5f, r, ripplePaint)
        }
    }

    private fun drawPortraitVista(
        canvas: Canvas,
        bmp: Bitmap,
        width: Int,
        height: Int,
        progress: Float,
        rotDir: Float,
        panAngle: Float,
        interactiveScale: Float,
        lockShiftY: Float,
        alpha255: Int
    ) {
        val bw = bmp.width.toFloat().coerceAtLeast(1f)
        val bh = bmp.height.toFloat().coerceAtLeast(1f)
        // Cover screen cleanly with margin for gentle rotation, swipe & lock/app depth
        val coverScale = maxOf(width / bw, height / bh) * 1.12f
        val zoom = (MIN_ZOOM + (MAX_ZOOM - MIN_ZOOM) * progress) * interactiveScale
        val halfW = (bw * coverScale * zoom) * 0.5f
        val halfH = (bh * coverScale * zoom) * 0.5f

        val driftRadius = minOf(width, height) * 0.024f * progress
        val cx = width * 0.5f +
            cos(panAngle) * driftRadius +
            smoothPage * width * 0.045f
        val cy = height * 0.5f +
            sin(panAngle) * driftRadius +
            lockShiftY

        val angleDeg = (progress - 0.5f) * 4.4f * rotDir

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(angleDeg)
        drawRect.set(-halfW, -halfH, halfW, halfH)
        bmpPaint.alpha = alpha255
        canvas.drawBitmap(bmp, null, drawRect, bmpPaint)
        canvas.restore()
    }

    private fun drawSubtleStarlight(
        canvas: Canvas,
        width: Int,
        height: Int,
        lockBlend: Float,
        smoothZoom: Float,
        alphaScale: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f
        // Deeper 2nd-layer parallax for stars during Lock <-> Home & App <-> Home zoom
        val starZoom = 1f + lockBlend.coerceIn(0f, 1f) * 0.09f + smoothZoom.coerceIn(0f, 1f) * 0.11f
        val starShiftY = -lockBlend.coerceIn(0f, 1f) * h * 0.042f

        for (i in 0 until STAR_COUNT) {
            val baseX = ((starX[i] * w + smoothPage * w * 0.07f * starDepth[i]) % w + w) % w
            val baseY = starY[i] * h
            val px = cx + (baseX - cx) * starZoom
            val py = cy + (baseY - cy) * starZoom + starShiftY * starDepth[i]
            if (px < -4f || px > w + 4f || py < -4f || py > h + 4f) continue
            val tw = 0.35f + 0.65f * (0.5f + 0.5f * sin(totalTime * 1.35f + starPhase[i]))
            val a = (tw * alphaScale * 135f).toInt().coerceIn(0, 255)
            if (a <= 4) continue
            starPaint.color = (starColor[i] and 0x00FFFFFF) or (a shl 24)
            canvas.drawCircle(px, py, starSize[i], starPaint)
        }
    }

    fun currentWallpaperColors(): WallpaperColors {
        return WallpaperColors(
            Color.valueOf(accentColor),
            Color.valueOf(primaryColor),
            Color.valueOf(secondaryColor),
            WallpaperColors.HINT_SUPPORTS_DARK_THEME
        )
    }

    fun currentPrimaryColor(): Int = primaryColor
    fun currentSecondaryColor(): Int = secondaryColor
    fun currentAccentColor(): Int = accentColor

    private fun computeCircadianDim(config: AuraConfig): Float {
        if (!config.circadianComfort) return 1.0f
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f
        return when {
            hour >= 23f || hour < 5.5f -> 0.86f
            hour in 21f..23f -> lerp(1.0f, 0.86f, (hour - 21f) / 2f)
            hour in 5.5f..7.5f -> lerp(0.86f, 1.0f, (hour - 5.5f) / 2f)
            else -> 1.0f
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
