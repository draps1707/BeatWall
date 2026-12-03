package com.beatwall.lyrics

import android.app.WallpaperColors
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * BeatWall v12.8 — Ananta (Live NASA Real-Imagery Infinite Cosmic Loop Engine)
 *
 * A seamless, never-ending logarithmic zoom ("Yatha Pinde Tatha Brahmande") cycling
 * continuously through 7 authentic NASA public-domain spacecraft & telescope photographs
 * plus the luminous Ouroboros Inner-Spark / Quantum-Neural bridge:
 *   0. Live NASA GIBS VIIRS Satellite (today's clouds over your exact saved city)
 *   1. Live NASA DSCOVR EPIC Full-Disc Earth (from 1 million miles away)
 *   2. NASA Cassini Saturn & Rings
 *   3. NASA JWST Carina Nebula — Cosmic Cliffs
 *   4. NASA Hubble Whirlpool Spiral Galaxy (M51)
 *   5. NASA JWST First Deep Field (SMACS 0723)
 *   6. NASA Hubble Ultra Deep Field / Cosmic Clusters
 *   7. Inner Spark / Quantum-Neural Ouroboros Mirror (blooms back into Live Earth!)
 *
 * Hardware & thermal discipline:
 *   - Peak RAM <= 16 MB (4-slot LruCache of 1024x1024 circularly feathered WebP plates)
 *   - GPU texture sampling of 2-3 active shells + lean 12-uniform AGSL nebula backdrop
 *   - Adaptive refresh rate (~32 fps calm cosmic drift, instant 120 Hz on gestures/unlock)
 */
class CosmicLoopEngine(context: Context) {

    companion object {
        private const val REALM_COUNT = 8
        private const val CYCLE_DURATION_SEC = 72.0f // 9s per stage — meditative & hypnotic
        private const val ZOOM_RATE = 2.02f          // exp(-1.35*2.02)=0.065 .. exp(0)=1.0 .. exp(1.35*2.02)=15.3
        private const val VISIBLE_HALF_SPAN = 1.35f
        private const val STAR_COUNT = 96

        // Lean, SkSL-safe AGSL cosmic nebula backdrop (12 uniforms, zero 'f' suffixes, zero uZoom)
        private const val AGSL_COSMIC_NEBULA = """
uniform float2 uRes;
uniform float uTime;
uniform float2 uOffset;
uniform float2 uN0;
uniform float2 uN1;
uniform float2 uN2;
uniform float3 uCol0;
uniform float3 uCol1;
uniform float3 uCol2;
uniform float uPulse;
uniform float uNightDim;
uniform float uAlpha;

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / uRes;
    float aspect = uRes.x / max(uRes.y, 1.0);
    float2 p = (uv - float2(0.5, 0.5)) * float2(aspect, 1.0);

    float2 q = p + uOffset * 0.14;
    float w1 = sin(q.y * 2.5 + uTime * 0.30) * 0.08;
    float w2 = cos(q.x * 2.3 - uTime * 0.25) * 0.08;
    float2 wp = q + float2(w1, w2);

    float d0 = dot(wp - uN0, wp - uN0);
    float d1 = dot(wp - uN1, wp - uN1);
    float d2 = dot(wp - uN2, wp - uN2);

    float g0 = exp(-d0 * 2.6);
    float g1 = exp(-d1 * 2.2);
    float g2 = exp(-d2 * 2.8);

    // True OLED pitch-black space void with subtle harmonizing cosmic glow
    float3 voidCol = float3(0.005, 0.008, 0.020);
    float3 neb = uCol0 * (g0 * 0.28) + uCol1 * (g1 * 0.24) + uCol2 * (g2 * 0.20);

    float r2 = dot(p, p);
    float coreGlow = exp(-r2 * 5.8) * 0.10;
    float3 col = voidCol + neb + mix(uCol0, uCol2, 0.5) * coreGlow;

    if (uPulse > 0.005) {
        float r = sqrt(max(r2, 0.0001));
        float dr = (r - (1.0 - uPulse) * 0.95) * 14.0;
        float ring = exp(-(dr * dr)) * uPulse * 0.42;
        col += mix(uCol0, float3(0.85, 0.95, 1.0), 0.5) * ring;
    }

    float vig = clamp(1.0 - r2 * 0.62, 0.25, 1.0);
    col *= vig * uNightDim;

    float dither = (fract(sin(dot(fragCoord, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;
    col = clamp(col + dither, 0.0, 1.0);

    return half4(half3(col), half(uAlpha));
}
"""
    }

    private val assets = NasaCosmicAssetManager.getInstance(context)
    private var lastPrefetchRealm = -1

    // Harmonizing OLED backdrop nebula palettes for all 8 stages
    private val realmNebula0 = arrayOf(
        floatArrayOf(0.08f, 0.52f, 0.88f), // 0: GIBS Satellite (Sky Sapphire)
        floatArrayOf(0.06f, 0.44f, 0.90f), // 1: EPIC Full Earth (Ocean Blue)
        floatArrayOf(0.88f, 0.60f, 0.20f), // 2: Cassini Saturn (Warm Ring Gold)
        floatArrayOf(0.86f, 0.42f, 0.18f), // 3: JWST Carina Nebula (Cosmic Amber)
        floatArrayOf(0.32f, 0.22f, 0.82f), // 4: Hubble M51 Galaxy (Indigo Violet)
        floatArrayOf(0.24f, 0.46f, 0.86f), // 5: JWST Deep Field (Deep Sapphire)
        floatArrayOf(0.50f, 0.20f, 0.84f), // 6: Ultra Deep Field (Amethyst)
        floatArrayOf(0.88f, 0.66f, 0.22f)  // 7: Ouroboros Inner Spark (Golden Bindu)
    )
    private val realmNebula1 = arrayOf(
        floatArrayOf(0.10f, 0.68f, 0.62f), // 0: GIBS (Emerald Land/Sea)
        floatArrayOf(0.08f, 0.72f, 0.68f), // 1: EPIC (Aurora Teal)
        floatArrayOf(0.58f, 0.26f, 0.52f), // 2: Saturn (Rose Space)
        floatArrayOf(0.14f, 0.58f, 0.82f), // 3: Carina (Nebula Cyan)
        floatArrayOf(0.76f, 0.24f, 0.62f), // 4: M51 (Rose Arm)
        floatArrayOf(0.74f, 0.34f, 0.56f), // 5: Deep Field (Lensed Gold-Rose)
        floatArrayOf(0.10f, 0.66f, 0.86f), // 6: Cluster (Cosmic Cyan)
        floatArrayOf(0.12f, 0.70f, 0.78f)  // 7: Inner Spark (Cyan-Teal)
    )
    private val realmNebula2 = arrayOf(
        floatArrayOf(0.20f, 0.28f, 0.74f), // 0: GIBS
        floatArrayOf(0.24f, 0.24f, 0.74f), // 1: EPIC
        floatArrayOf(0.18f, 0.36f, 0.80f), // 2: Saturn
        floatArrayOf(0.92f, 0.68f, 0.26f), // 3: Carina
        floatArrayOf(0.92f, 0.66f, 0.28f), // 4: M51
        floatArrayOf(0.92f, 0.72f, 0.30f), // 5: Deep Field
        floatArrayOf(0.90f, 0.68f, 0.28f), // 6: Cluster
        floatArrayOf(0.58f, 0.24f, 0.82f)  // 7: Inner Spark
    )

    // Continuous time & infinite loop phase
    private var totalTime = 0f
    private var loopPhase = 1.0f // Start right on Live NASA Full-Disc Earth
    private var targetJumpPhase = 0f
    private var unlockImpulseVel = 0f
    private var chargeRipple = 0f
    private var lastShuffleSeed = -1

    // Smooth parallax inputs
    private var smoothPage = 0f
    private var smoothTiltX = 0f
    private var smoothTiltY = 0f

    // Song-Soul tinting
    private var songPrimary = floatArrayOf(0.22f, 0.74f, 0.97f)
    private var songSecondary = floatArrayOf(0.58f, 0.24f, 0.86f)
    private var songAccent = floatArrayOf(0.95f, 0.72f, 0.28f)
    private var songBlend = 0f
    private var songReleasing = false

    private val curCol0 = floatArrayOf(0.10f, 0.48f, 0.88f)
    private val curCol1 = floatArrayOf(0.45f, 0.22f, 0.78f)
    private val curCol2 = floatArrayOf(0.90f, 0.66f, 0.26f)

    // AGSL shader state
    private var runtimeShader: RuntimeShader? = null
    private var shaderInitAttempted = false
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Reusable paints & rects (zero per-frame allocations)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val plateDstRect = RectF(-152f, -152f, 152f, 152f)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val clipCirclePath = Path().apply { addCircle(0f, 0f, 100f, Path.Direction.CW) }
    private val tempRect = RectF()

    // Precomputed starfield arrays
    private val starAngle = FloatArray(STAR_COUNT)
    private val starBaseZ = FloatArray(STAR_COUNT)
    private val starSize = FloatArray(STAR_COUNT)
    private val starPhase = FloatArray(STAR_COUNT)
    private val starColor = IntArray(STAR_COUNT)

    // Precomputed Ouroboros Mirror (Stage 7) iris filaments
    private val irisCos = FloatArray(36)
    private val irisSin = FloatArray(36)
    private val irisLen = FloatArray(36)

    // Pre-allocated unit-space gradients for Stage 7 (Ouroboros Mirror) & instant offline fallback
    private val unitIrisOuterGrad = RadialGradient(
        0f, 0f, 148f,
        intArrayOf(0x00000000, 0xCC22D3EE.toInt(), 0xE6F59E0B.toInt(), 0x888B5CF6.toInt(), 0x00000000),
        floatArrayOf(0.18f, 0.42f, 0.64f, 0.84f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitPupilGrad = RadialGradient(
        0f, 0f, 44f,
        intArrayOf(0xFF02040A.toInt(), 0xEE040712.toInt(), 0x991E3A8A.toInt(), 0x00000000),
        floatArrayOf(0.0f, 0.58f, 0.85f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitEarthHaloGrad = RadialGradient(
        0f, 0f, 148f,
        intArrayOf(0x00000000, 0xCC38BDF8.toInt(), 0x660EA5E9.toInt(), 0x00000000),
        floatArrayOf(0.62f, 0.70f, 0.84f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitEarthOceanGrad = RadialGradient(
        -28f, -28f, 138f,
        intArrayOf(0xFF38BDF8.toInt(), 0xFF1D4ED8.toInt(), 0xFF0F2666.toInt(), 0xFF040B24.toInt()),
        floatArrayOf(0.0f, 0.42f, 0.78f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitEarthShadowGrad = LinearGradient(
        -60f, -60f, 92f, 92f,
        intArrayOf(0x00000000, 0x22020617, 0xCC020617.toInt()),
        floatArrayOf(0.0f, 0.52f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitFallbackSpaceGrad = RadialGradient(
        0f, 0f, 148f,
        intArrayOf(0xFFFDE68A.toInt(), 0xBB8B5CF6.toInt(), 0x6638BDF8.toInt(), 0x00000000),
        floatArrayOf(0.0f, 0.34f, 0.68f, 1.0f),
        Shader.TileMode.CLAMP
    )

    init {
        var seed = 0x5A17C05EL
        fun nextFloat(): Float {
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            return ((seed ushr 33).toInt() and 0x7FFFFFFF) / 2147483647.0f
        }
        val starPalette = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFFE0F2FE.toInt(), 0xFFBAE6FD.toInt(),
            0xFFFEF3C7.toInt(), 0xFFDDD6FE.toInt(), 0xFFFBCFE8.toInt()
        )
        for (i in 0 until STAR_COUNT) {
            starAngle[i] = nextFloat() * (2.0 * PI).toFloat()
            starBaseZ[i] = nextFloat()
            starSize[i] = 0.80f + nextFloat() * 1.85f
            starPhase[i] = nextFloat() * (2.0 * PI).toFloat()
            starColor[i] = starPalette[i % starPalette.size]
        }
        for (i in 0 until 36) {
            val a = (i / 36.0f) * (2.0 * PI).toFloat()
            irisCos[i] = cos(a)
            irisSin[i] = sin(a)
            irisLen[i] = 74f + (if (i % 2 == 0) 26f else 12f) + nextFloat() * 14f
        }
    }

    fun seedFromMusicArt(art: ProcessedArt?) {
        if (art == null) return
        songPrimary = intToRgb(art.primaryGlowColor)
        songSecondary = intToRgb(art.secondaryGlowColor)
        songAccent = intToRgb(art.lyricAccentColor)
        songBlend = 0.36f
        songReleasing = false
    }

    fun beginSongSoulRelease() {
        songReleasing = true
    }

    fun nudgeFreshOnUnlock() {
        unlockImpulseVel = (unlockImpulseVel + 0.55f).coerceAtMost(0.95f)
        assets.ensureSyncedAsync()
    }

    fun triggerChargingRipple() {
        chargeRipple = 1.0f
    }

    fun isActivelyAnimatingExtra(): Boolean {
        return chargeRipple > 0.01f || unlockImpulseVel > 0.015f || abs(targetJumpPhase) > 0.015f
    }

    fun isGestureActive(targetPageOffset: Float): Boolean {
        return abs(targetPageOffset - smoothPage) > 0.008f ||
            abs(unlockImpulseVel) > 0.02f ||
            abs(targetJumpPhase) > 0.02f ||
            chargeRipple > 0.01f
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

        // Ensure NASA public-domain plates are cached & daily live Earth is fresh (non-blocking)
        assets.ensureSyncedAsync()

        if (lastShuffleSeed != -1 && config.paletteShuffleSeed != lastShuffleSeed) {
            targetJumpPhase += 1.0f
        }
        lastShuffleSeed = config.paletteShuffleSeed

        val baseRate = REALM_COUNT.toFloat() / CYCLE_DURATION_SEC
        var deltaPhase = baseRate * dt

        if (unlockImpulseVel > 0.001f) {
            deltaPhase += unlockImpulseVel * dt
            unlockImpulseVel *= exp(-dt * 2.2f)
            if (unlockImpulseVel < 0.002f) unlockImpulseVel = 0f
        }
        if (targetJumpPhase > 0.001f) {
            val stepJump = targetJumpPhase * (1f - exp(-dt * 3.8f))
            deltaPhase += stepJump
            targetJumpPhase -= stepJump
            if (targetJumpPhase < 0.002f) targetJumpPhase = 0f
        }

        loopPhase = (loopPhase + deltaPhase) % REALM_COUNT.toFloat()
        if (loopPhase < 0f) loopPhase += REALM_COUNT.toFloat()

        // Proactively warm adjacent NASA plates in the 4-slot RAM LRU cache
        val curIdx = loopPhase.toInt().coerceIn(0, REALM_COUNT - 1)
        if (curIdx != lastPrefetchRealm) {
            lastPrefetchRealm = curIdx
            assets.prefetchAround(curIdx, REALM_COUNT)
        }

        if (chargeRipple > 0f) {
            chargeRipple = (chargeRipple - dt * 0.72f).coerceAtLeast(0f)
        }
        if (songReleasing && songBlend > 0f) {
            songBlend = (songBlend - dt * 0.018f).coerceAtLeast(0f)
        }

        val pLerp = 1f - exp(-dt * 9.0f)
        smoothPage += (targetPageOffset - smoothPage) * pLerp
        val tLerp = 1f - exp(-dt * 4.5f)
        val tX = if (config.tiltShimmer) rawTiltX else 0f
        val tY = if (config.tiltShimmer) rawTiltY else 0f
        smoothTiltX += (tX - smoothTiltX) * tLerp
        smoothTiltY += (tY - smoothTiltY) * tLerp

        val idx0 = curIdx
        val idx1 = (idx0 + 1) % REALM_COUNT
        val frac = smoothstep(0f, 1f, loopPhase - idx0)
        val sBlend = if (config.inheritSongPalette) songBlend else 0f
        for (c in 0..2) {
            val base0 = lerp(realmNebula0[idx0][c], realmNebula0[idx1][c], frac)
            val base1 = lerp(realmNebula1[idx0][c], realmNebula1[idx1][c], frac)
            val base2 = lerp(realmNebula2[idx0][c], realmNebula2[idx1][c], frac)
            curCol0[c] = lerp(base0, songPrimary[c], sBlend)
            curCol1[c] = lerp(base1, songSecondary[c], sBlend)
            curCol2[c] = lerp(base2, songAccent[c], sBlend)
        }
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

        // 1. Deep OLED pitch-black space & subtle harmonizing nebula backdrop
        drawNebulaBackdrop(canvas, width, height, nightDim, alphaF)

        val cx = width * 0.5f + smoothPage * width * 0.045f + smoothTiltX * width * 0.032f
        val cy = height * 0.48f + smoothTiltY * height * 0.028f
        val minDim = minOf(width, height).toFloat()

        // 2. Continuous logarithmic 3D starfield
        drawLogarithmicStarfield(canvas, cx, cy, minDim, nightDim, alphaF)

        // 3. The 8-Stage Real NASA Photographic Infinite Zoom (only 2-3 active shells drawn)
        val heroBaseRadius = minDim * 0.44f
        val baseIdx = loopPhase.toInt()
        for (pass in 0 until REALM_COUNT) {
            // Render back-to-front: emerging center plate first, expanding foreground plate on top
            val realmIdx = ((baseIdx + 2 - pass) % REALM_COUNT + REALM_COUNT) % REALM_COUNT
            val d = wrapSigned(loopPhase - realmIdx.toFloat(), REALM_COUNT.toFloat())
            if (d < -VISIBLE_HALF_SPAN || d > VISIBLE_HALF_SPAN) continue

            val fadeIn = smoothstep(-VISIBLE_HALF_SPAN, -0.32f, d)
            val fadeOut = 1f - smoothstep(0.52f, VISIBLE_HALF_SPAN, d)
            val realmAlpha = (fadeIn * fadeOut * alphaF * nightDim).coerceIn(0f, 1f)
            if (realmAlpha <= 0.008f) continue

            val expScale = exp(d * ZOOM_RATE)
            val unitScale = (heroBaseRadius / 100f) * expScale
            val depthFactor = (0.4f + 0.6f * ((d + VISIBLE_HALF_SPAN) / (2f * VISIBLE_HALF_SPAN))).coerceIn(0.3f, 1.3f)
            val rcx = cx + smoothTiltX * minDim * 0.035f * depthFactor + smoothPage * minDim * 0.03f * depthFactor
            val rcy = cy + smoothTiltY * minDim * 0.030f * depthFactor

            canvas.save()
            canvas.translate(rcx, rcy)
            canvas.scale(unitScale, unitScale)

            if (realmIdx < NasaCosmicAssetManager.NASA_PLATE_COUNT) {
                val bmp = assets.getPlate(realmIdx)
                if (bmp != null && !bmp.isRecycled) {
                    drawNasaPhotoPlate(canvas, bmp, realmIdx, realmAlpha)
                } else {
                    drawInstantFallback(canvas, realmIdx, realmAlpha)
                }
            } else {
                // Stage 7: Luminous Ouroboros Inner Spark & Sacred Orbitals closing the infinite loop
                drawOuroborosMirror(canvas, realmAlpha)
            }

            canvas.restore()
        }
    }

    private fun drawNasaPhotoPlate(canvas: Canvas, bmp: Bitmap, realmIdx: Int, alpha: Float) {
        val dir = if (realmIdx % 2 == 0) 1f else -1f
        val slowRot = totalTime * 2.2f * dir + realmIdx * 17f
        canvas.rotate(slowRot)
        bitmapPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
        canvas.drawBitmap(bmp, null, plateDstRect, bitmapPaint)
    }

    private fun drawInstantFallback(canvas: Canvas, realmIdx: Int, alpha: Float) {
        val a255 = (alpha * 255f).toInt().coerceIn(0, 255)
        if (realmIdx <= 1) {
            fillPaint.shader = unitEarthHaloGrad
            fillPaint.alpha = a255
            canvas.drawCircle(0f, 0f, 148f, fillPaint)
            canvas.save()
            canvas.clipPath(clipCirclePath)
            fillPaint.shader = unitEarthOceanGrad
            canvas.drawCircle(0f, 0f, 100f, fillPaint)
            fillPaint.shader = unitEarthShadowGrad
            canvas.drawCircle(0f, 0f, 100f, fillPaint)
            fillPaint.shader = null
            canvas.restore()
        } else {
            fillPaint.shader = unitFallbackSpaceGrad
            fillPaint.alpha = a255
            canvas.drawCircle(0f, 0f, 148f, fillPaint)
            fillPaint.shader = null
        }
    }

    // Stage 7: Luminous Inner Spark / Quantum-Neural Ouroboros Mirror
    private fun drawOuroborosMirror(canvas: Canvas, alpha: Float) {
        val a255 = (alpha * 255f).toInt().coerceIn(0, 255)
        canvas.rotate(totalTime * 3.0f)

        fillPaint.shader = unitIrisOuterGrad
        fillPaint.alpha = a255
        canvas.drawCircle(0f, 0f, 148f, fillPaint)

        strokePaint.shader = null
        val breath = 1f + 0.04f * sin(totalTime * 1.8f)
        for (i in 0 until 36) {
            strokePaint.color = if (i % 3 != 0) 0xFFFBBF24.toInt() else 0xFF38BDF8.toInt()
            strokePaint.alpha = (a255 * (if (i % 2 == 0) 0.55f else 0.30f)).toInt()
            strokePaint.strokeWidth = if (i % 2 == 0) 2.2f else 1.2f
            val r0 = 36f
            val r1 = irisLen[i] * breath
            canvas.drawLine(irisCos[i] * r0, irisSin[i] * r0, irisCos[i] * r1, irisSin[i] * r1, strokePaint)
        }

        // 3 sacred orbital rings uniting microcosm (atom) and macrocosm (cosmos)
        val orbitColors = intArrayOf(0xFF22D3EE.toInt(), 0xFFF472B6.toInt(), 0xFFFBBF24.toInt())
        for (o in 0..2) {
            canvas.save()
            canvas.rotate(o * 60f + totalTime * 4.5f)
            strokePaint.color = orbitColors[o]
            strokePaint.alpha = (a255 * 0.55f).toInt()
            strokePaint.strokeWidth = 2.0f
            tempRect.set(-116f, -40f, 116f, 40f)
            canvas.drawOval(tempRect, strokePaint)
            canvas.restore()
        }

        fillPaint.shader = unitPupilGrad
        fillPaint.alpha = a255
        canvas.drawCircle(0f, 0f, 44f, fillPaint)
        fillPaint.shader = null
    }

    private fun drawNebulaBackdrop(
        canvas: Canvas,
        width: Int,
        height: Int,
        nightDim: Float,
        alphaF: Float
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!shaderInitAttempted) {
                shaderInitAttempted = true
                runtimeShader = try {
                    RuntimeShader(AGSL_COSMIC_NEBULA)
                } catch (_: Throwable) {
                    null
                }
            }
            val rs = runtimeShader
            if (rs != null) {
                val t = totalTime * 0.32f
                rs.setFloatUniform("uRes", width.toFloat(), height.toFloat())
                rs.setFloatUniform("uTime", totalTime)
                rs.setFloatUniform("uOffset", smoothPage * 0.6f + smoothTiltX * 0.45f, smoothTiltY * 0.45f)
                rs.setFloatUniform("uN0", cos(t * 0.7f) * 0.32f, sin(t * 0.55f) * 0.30f)
                rs.setFloatUniform("uN1", cos(t * 0.5f + 2.1f) * 0.36f, sin(t * 0.65f + 1.4f) * 0.34f)
                rs.setFloatUniform("uN2", cos(t * 0.6f + 4.2f) * 0.28f, sin(t * 0.45f + 3.6f) * 0.32f)
                rs.setFloatUniform("uCol0", curCol0[0], curCol0[1], curCol0[2])
                rs.setFloatUniform("uCol1", curCol1[0], curCol1[1], curCol1[2])
                rs.setFloatUniform("uCol2", curCol2[0], curCol2[1], curCol2[2])
                rs.setFloatUniform("uPulse", chargeRipple)
                rs.setFloatUniform("uNightDim", nightDim)
                rs.setFloatUniform("uAlpha", alphaF)
                shaderPaint.shader = rs
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shaderPaint)
                return
            }
        }
        fallbackPaint.shader = null
        fallbackPaint.color = Color.argb((alphaF * 255).toInt(), 2, 4, 12)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackPaint)
    }

    private fun drawLogarithmicStarfield(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        minDim: Float,
        nightDim: Float,
        alphaF: Float
    ) {
        val scroll = loopPhase * 0.40f
        for (i in 0 until STAR_COUNT) {
            val z = (starBaseZ[i] + scroll) % 1.0f
            val r = minDim * 0.022f * exp(z * 3.85f)
            val px = cx + cos(starAngle[i]) * r + smoothTiltX * minDim * 0.06f * z
            val py = cy + sin(starAngle[i]) * r + smoothTiltY * minDim * 0.05f * z

            val fadeIn = smoothstep(0.0f, 0.18f, z)
            val fadeOut = 1f - smoothstep(0.82f, 1.0f, z)
            val twinkle = 0.70f + 0.30f * sin(totalTime * 2.2f + starPhase[i])
            val a = (fadeIn * fadeOut * twinkle * nightDim * alphaF * 215f).toInt().coerceIn(0, 255)
            if (a <= 4) continue

            starPaint.color = (starColor[i] and 0x00FFFFFF) or (a shl 24)
            val rad = starSize[i] * (0.45f + 1.15f * z)
            canvas.drawCircle(px, py, rad, starPaint)
        }
    }

    fun currentWallpaperColors(): WallpaperColors {
        return WallpaperColors(
            Color.valueOf(currentAccentColor()),
            Color.valueOf(currentPrimaryColor()),
            Color.valueOf(currentSecondaryColor()),
            WallpaperColors.HINT_SUPPORTS_DARK_THEME
        )
    }

    fun currentPrimaryColor(): Int = rgbToInt(curCol0)
    fun currentSecondaryColor(): Int = rgbToInt(curCol1)
    fun currentAccentColor(): Int = rgbToInt(curCol2)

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

    private fun wrapSigned(x: Float, period: Float): Float {
        var r = x % period
        if (r > period * 0.5f) r -= period
        if (r < -period * 0.5f) r += period
        return r
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun intToRgb(c: Int): FloatArray = floatArrayOf(
        Color.red(c) / 255f,
        Color.green(c) / 255f,
        Color.blue(c) / 255f
    )

    private fun rgbToInt(rgb: FloatArray): Int = Color.rgb(
        (rgb[0].coerceIn(0f, 1f) * 255f).toInt(),
        (rgb[1].coerceIn(0f, 1f) * 255f).toInt(),
        (rgb[2].coerceIn(0f, 1f) * 255f).toInt()
    )
}
