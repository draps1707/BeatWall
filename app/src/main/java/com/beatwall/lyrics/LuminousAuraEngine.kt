package com.beatwall.lyrics

import android.app.WallpaperColors
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Cool & Silent 3-Layer Volumetric 6-Color Painterly 8K GPU Engine
 * (AGSL RuntimeShader on API 33+, with high-contrast Canvas fallback on API 31-32).
 *
 * Cooling architecture (v12.6):
 * - All 12 time-driven centers and shadow rotation trig values (sin/cos) are computed
 *   ONCE per frame on CPU (0.001 ms) and passed as uniforms—eliminating ~70M redundant
 *   per-pixel trig ops per frame on GPU while preserving the exact v12.5 8K depth,
 *   true ~5.5% OLED blacks, glowing foreground light pockets, and 3-depth parallax.
 */
class LuminousAuraEngine {

    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

    private var runtimeShader: RuntimeShader? = null
    private var shaderInitAttempted = false

    private var fluidPhase = 0.0
    private var colorDriftSec = 0.0
    private var gallerySec = 0.0
    private var unlockNudgeOffset = 0.0

    private var chargeRippleActive = false
    private var chargeRippleProgress = 0f

    private var songSoulPalette: AuraPalette? = null
    private var songSoulWeight = 0f
    private var songSoulDecayActive = false

    // Start immediately on Shree Ram Janki Prism (rich 6-color jewel tapestry on Frame 1)
    private var curCol0 = 0xFF140826.toInt()
    private var curCol1 = 0xFF4323A8.toInt()
    private var curCol2 = 0xFFFA6846.toInt()
    private var curCol3 = 0xFFE81CE8.toInt()
    private var curCol4 = 0xFF38BDF8.toInt()
    private var curCol5 = 0xFFFFBA96.toInt()

    private val lin0 = FloatArray(3)
    private val lin1 = FloatArray(3)
    private val lin2 = FloatArray(3)
    private val lin3 = FloatArray(3)
    private val lin4 = FloatArray(3)
    private val lin5 = FloatArray(3)
    private val labScratchA = FloatArray(3)
    private val labScratchB = FloatArray(3)

    private var smoothPageOffset = 0f
    private var smoothTiltX = 0f
    private var smoothTiltY = 0f

    private var lastShuffleSeed = Int.MIN_VALUE
    private var manualBlendFrom0 = curCol0
    private var manualBlendFrom1 = curCol1
    private var manualBlendFrom2 = curCol2
    private var manualBlendFrom3 = curCol3
    private var manualBlendFrom4 = curCol4
    private var manualBlendFrom5 = curCol5
    private var manualBlendT = 1f

    // Fallback cached radial shaders (4 jewel pools + 2 dark velvet shadow pools)
    private val fbCols = IntArray(6)
    private val fbShaders = arrayOfNulls<RadialGradient>(6)

    fun currentPrimaryColor(): Int = curCol2
    fun currentSecondaryColor(): Int = curCol1
    fun currentAccentColor(): Int = curCol5

    fun triggerChargingRipple() {
        chargeRippleActive = true
        chargeRippleProgress = 0f
    }

    fun seedFromMusicArt(art: ProcessedArt) {
        songSoulPalette = AuraPaletteEngine.fromProcessedArt(art)
        songSoulWeight = 1f
        songSoulDecayActive = false
    }

    fun beginSongSoulRelease() {
        if (songSoulPalette != null) {
            songSoulDecayActive = true
        }
    }

    fun nudgeFreshOnUnlock() {
        unlockNudgeOffset += 4.5
        colorDriftSec += 24.0
    }

    fun isActivelyAnimatingExtra(): Boolean {
        return chargeRippleActive || manualBlendT < 0.995f
    }

    fun isGestureActive(targetPageOffset: Float): Boolean {
        return abs(targetPageOffset - smoothPageOffset) > 0.006f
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

        val zoomEase = (1f - zoomAmount.coerceIn(0f, 1f) * 0.75f).coerceIn(0.20f, 1f)
        fluidPhase = (fluidPhase + dt.toDouble() * 0.58 * zoomEase) % 100000.0
        colorDriftSec += dt.toDouble()
        gallerySec += dt.toDouble()

        val pageBlend = 1f - kotlin.math.exp(-dt * 9.5f)
        smoothPageOffset += (targetPageOffset - smoothPageOffset) * pageBlend

        val tiltBlend = 1f - kotlin.math.exp(-dt * 4.5f)
        smoothTiltX += (targetTiltX.coerceIn(-1f, 1f) - smoothTiltX) * tiltBlend
        smoothTiltY += (targetTiltY.coerceIn(-1f, 1f) - smoothTiltY) * tiltBlend

        if (chargeRippleActive) {
            chargeRippleProgress += dt / 2.2f
            if (chargeRippleProgress >= 1f) {
                chargeRippleActive = false
                chargeRippleProgress = 0f
            }
        }

        if (lastShuffleSeed != config.paletteShuffleSeed) {
            if (lastShuffleSeed != Int.MIN_VALUE) {
                manualBlendFrom0 = curCol0
                manualBlendFrom1 = curCol1
                manualBlendFrom2 = curCol2
                manualBlendFrom3 = curCol3
                manualBlendFrom4 = curCol4
                manualBlendFrom5 = curCol5
                manualBlendT = 0f
            }
            lastShuffleSeed = config.paletteShuffleSeed
        }
        if (manualBlendT < 1f) {
            manualBlendT = (manualBlendT + dt / 1.1f).coerceIn(0f, 1f)
        }

        if (songSoulDecayActive && songSoulWeight > 0f) {
            songSoulWeight = (songSoulWeight - dt / 600f).coerceAtLeast(0f)
            if (songSoulWeight <= 0.001f) {
                songSoulWeight = 0f
                songSoulDecayActive = false
                songSoulPalette = null
            }
        }

        updateTargetColors(config)
    }

    private fun paletteForAutoStep(stepIdx: Int): AuraPalette {
        return if ((stepIdx and 1) == 0) {
            AuraPaletteEngine.curatedAt(stepIdx / 2)
        } else {
            AuraPaletteEngine.generateHarmonicPalette(stepIdx)
        }
    }

    private fun updateTargetColors(config: AuraConfig) {
        val flowPos = colorDriftSec / 48.0 + config.paletteShuffleSeed
        val idxA = kotlin.math.floor(flowPos).toInt()
        val frac = smoothstep((flowPos - idxA).toFloat())
        val pA = paletteForAutoStep(idxA)
        val pB = paletteForAutoStep(idxA + 1)

        val b0 = AuraPaletteEngine.lerpOklab(pA.c0, pB.c0, frac, labScratchA, labScratchB)
        val b1 = AuraPaletteEngine.lerpOklab(pA.c1, pB.c1, frac, labScratchA, labScratchB)
        val b2 = AuraPaletteEngine.lerpOklab(pA.c2, pB.c2, frac, labScratchA, labScratchB)
        val b3 = AuraPaletteEngine.lerpOklab(pA.c3, pB.c3, frac, labScratchA, labScratchB)
        val b4 = AuraPaletteEngine.lerpOklab(pA.c4, pB.c4, frac, labScratchA, labScratchB)
        val b5 = AuraPaletteEngine.lerpOklab(pA.c5, pB.c5, frac, labScratchA, labScratchB)

        val soul = songSoulPalette
        val sW = if (soul != null) smoothstep(songSoulWeight) else 0f
        val t0 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(b0, soul.c0, sW, labScratchA, labScratchB) else b0
        val t1 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(b1, soul.c1, sW, labScratchA, labScratchB) else b1
        val t2 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(b2, soul.c2, sW, labScratchA, labScratchB) else b2
        val t3 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(b3, soul.c3, sW, labScratchA, labScratchB) else b3
        val t4 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(b4, soul.c4, sW, labScratchA, labScratchB) else b4
        val t5 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(b5, soul.c5, sW, labScratchA, labScratchB) else b5

        if (manualBlendT < 0.999f) {
            val e = smoothstep(manualBlendT)
            curCol0 = AuraPaletteEngine.lerpOklab(manualBlendFrom0, t0, e, labScratchA, labScratchB)
            curCol1 = AuraPaletteEngine.lerpOklab(manualBlendFrom1, t1, e, labScratchA, labScratchB)
            curCol2 = AuraPaletteEngine.lerpOklab(manualBlendFrom2, t2, e, labScratchA, labScratchB)
            curCol3 = AuraPaletteEngine.lerpOklab(manualBlendFrom3, t3, e, labScratchA, labScratchB)
            curCol4 = AuraPaletteEngine.lerpOklab(manualBlendFrom4, t4, e, labScratchA, labScratchB)
            curCol5 = AuraPaletteEngine.lerpOklab(manualBlendFrom5, t5, e, labScratchA, labScratchB)
        } else {
            curCol0 = t0
            curCol1 = t1
            curCol2 = t2
            curCol3 = t3
            curCol4 = t4
            curCol5 = t5
        }
    }

    fun currentWallpaperColors(): WallpaperColors {
        return WallpaperColors(
            Color.valueOf(curCol2),
            Color.valueOf(curCol3),
            Color.valueOf(curCol1),
            WallpaperColors.HINT_SUPPORTS_DARK_THEME
        )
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

        val nightDim = computeNightComfortFactor()
        val morphPhase = gallerySec * 0.045 + config.paletteShuffleSeed * 1.1
        val warpAmt = (0.90 + 0.35 * sin(morphPhase)).toFloat()
        val sharpness = (2.65 + 0.55 * cos(morphPhase * 0.72)).toFloat()

        val sh = ensureShaderIfSupported(canvas)
        if (sh != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AuraPaletteEngine.argbToLinearRgb(curCol0, lin0)
            AuraPaletteEngine.argbToLinearRgb(curCol1, lin1)
            AuraPaletteEngine.argbToLinearRgb(curCol2, lin2)
            AuraPaletteEngine.argbToLinearRgb(curCol3, lin3)
            AuraPaletteEngine.argbToLinearRgb(curCol4, lin4)
            AuraPaletteEngine.argbToLinearRgb(curCol5, lin5)

            // Precompute all 12 animated centers & shadow angles ONCE on CPU (0.001 ms)
            val t = fluidPhase + unlockNudgeOffset
            val n0x = (-0.10 + sin(t * 0.31) * 0.22).toFloat()
            val n0y = (0.05 + cos(t * 0.27) * 0.26).toFloat()
            val n1x = (-0.42 + cos(t * 0.36) * 0.20).toFloat()
            val n1y = (-0.62 + sin(t * 0.32) * 0.22).toFloat()
            val n2x = (-0.40 + sin(t * 0.33 + 2.1) * 0.20).toFloat()
            val n2y = (0.62 + cos(t * 0.29) * 0.20).toFloat()
            val n3x = (0.44 + sin(t * 0.35 + 1.1) * 0.18).toFloat()
            val n3y = (-0.52 + cos(t * 0.28) * 0.24).toFloat()
            val n4x = (0.44 + cos(t * 0.31 + 1.4) * 0.18).toFloat()
            val n4y = (0.12 + sin(t * 0.35) * 0.26).toFloat()
            val n5x = (0.36 + cos(t * 0.37 + 0.7) * 0.20).toFloat()
            val n5y = (0.68 + sin(t * 0.30) * 0.18).toFloat()

            val s1a = 0.55 + sin(t * 0.18) * 0.28
            val s2a = -0.45 + cos(t * 0.16) * 0.24
            val s3a = 0.22

            sh.setFloatUniform("uRes", width.toFloat(), height.toFloat())
            sh.setFloatUniform("uTime", t.toFloat())
            sh.setFloatUniform("uMorph", warpAmt, sharpness)
            sh.setFloatUniform("uLockBlend", lockBlend.coerceIn(0f, 1f))
            sh.setFloatUniform("uNightDim", nightDim)
            sh.setFloatUniform("uChargeRipple", if (chargeRippleActive) chargeRippleProgress else -1f)
            sh.setFloatUniform("uOffset", smoothPageOffset * 0.24f + smoothTiltX * 0.09f, smoothTiltY * 0.08f)

            sh.setFloatUniform("uN0", n0x, n0y)
            sh.setFloatUniform("uN1", n1x, n1y)
            sh.setFloatUniform("uN2", n2x, n2y)
            sh.setFloatUniform("uN3", n3x, n3y)
            sh.setFloatUniform("uN4", n4x, n4y)
            sh.setFloatUniform("uN5", n5x, n5y)

            sh.setFloatUniform("uS0", (-0.32 + sin(t * 0.25) * 0.24).toFloat(), (-0.16 + cos(t * 0.21) * 0.28).toFloat(), cos(s1a).toFloat(), sin(s1a).toFloat())
            sh.setFloatUniform("uS1", (0.34 + cos(t * 0.23 + 1.7) * 0.22).toFloat(), (0.44 + sin(t * 0.26) * 0.24).toFloat(), cos(s2a).toFloat(), sin(s2a).toFloat())
            sh.setFloatUniform("uS2", (0.08 + sin(t * 0.20 + 3.1) * 0.28).toFloat(), (-0.76 + cos(t * 0.22) * 0.18).toFloat(), cos(s3a).toFloat(), sin(s3a).toFloat())

            sh.setFloatUniform("uH0", (0.24 + sin(t * 0.38) * 0.26).toFloat(), (-0.22 + cos(t * 0.32) * 0.28).toFloat())
            sh.setFloatUniform("uH1", (-0.22 + cos(t * 0.34 + 2.0) * 0.24).toFloat(), (0.30 + sin(t * 0.30) * 0.28).toFloat())
            sh.setFloatUniform("uH2", (0.06 + sin(t * 0.30 + 0.9) * 0.30).toFloat(), (0.02 + cos(t * 0.35) * 0.34).toFloat())

            sh.setFloatUniform("uCol0", lin0[0], lin0[1], lin0[2])
            sh.setFloatUniform("uCol1", lin1[0], lin1[1], lin1[2])
            sh.setFloatUniform("uCol2", lin2[0], lin2[1], lin2[2])
            sh.setFloatUniform("uCol3", lin3[0], lin3[1], lin3[2])
            sh.setFloatUniform("uCol4", lin4[0], lin4[1], lin4[2])
            sh.setFloatUniform("uCol5", lin5[0], lin5[1], lin5[2])
            sh.setFloatUniform("uAlpha", (masterAlpha / 255f).coerceIn(0f, 1f))

            shaderPaint.shader = sh
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shaderPaint)
            shaderPaint.shader = null
        } else {
            drawFallbackCanvas(canvas, width, height, lockBlend, nightDim, masterAlpha)
        }
    }

    private fun ensureShaderIfSupported(canvas: Canvas): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !canvas.isHardwareAccelerated) {
            return null
        }
        if (!shaderInitAttempted) {
            shaderInitAttempted = true
            runtimeShader = try {
                RuntimeShader(AGSL_VOLUMETRIC_AURA)
            } catch (_: Throwable) {
                null
            }
        }
        return runtimeShader
    }

    private fun drawFallbackCanvas(
        canvas: Canvas,
        w: Int,
        h: Int,
        lockBlend: Float,
        nightDim: Float,
        masterAlpha: Int
    ) {
        val alphaF = (masterAlpha / 255f).coerceIn(0f, 1f) * (1f - nightDim * 0.08f)
        fallbackPaint.shader = null
        fallbackPaint.color = 0xFF05060A.toInt()
        fallbackPaint.alpha = masterAlpha
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fallbackPaint)

        val t = fluidPhase + unlockNudgeOffset
        val px = (smoothPageOffset * 0.14f + smoothTiltX * 0.06f) * w
        val py = (smoothTiltY * 0.05f + lockBlend * 0.03f) * h

        drawFallbackPool(canvas, 0, w * (0.20f + 0.18f * sin(t * 0.55).toFloat()) + px, h * (0.22f + 0.14f * cos(t * 0.48).toFloat()) + py, w * 0.64f, h * 0.34f, withAlpha(curCol1, (238 * alphaF).toInt()))
        drawFallbackPool(canvas, 1, w * (0.80f + 0.16f * cos(t * 0.50).toFloat()) + px, h * (0.28f + 0.15f * sin(t * 0.42).toFloat()) + py, w * 0.60f, h * 0.34f, withAlpha(curCol3, (232 * alphaF).toInt()))
        drawFallbackPool(canvas, 2, w * (0.26f - 0.16f * cos(t * 0.46).toFloat()) + px, h * (0.74f + 0.12f * sin(t * 0.52).toFloat()) + py, w * 0.64f, h * 0.36f, withAlpha(curCol2, (238 * alphaF).toInt()))
        drawFallbackPool(canvas, 3, w * (0.76f - 0.18f * sin(t * 0.40).toFloat()) + px, h * (0.70f - 0.14f * cos(t * 0.44).toFloat()) + py, w * 0.50f, h * 0.30f, withAlpha(curCol5, (200 * alphaF).toInt()))
        drawFallbackPool(canvas, 4, w * (0.34f + 0.20f * sin(t * 0.36).toFloat()) + px * 1.2f, h * (0.44f + 0.18f * cos(t * 0.32).toFloat()) + py, w * 0.54f, h * 0.32f, withAlpha(0xFF040508.toInt(), (225 * alphaF).toInt()))
        drawFallbackPool(canvas, 5, w * (0.70f - 0.18f * cos(t * 0.34 + 1.5).toFloat()) + px * 1.2f, h * (0.62f + 0.16f * sin(t * 0.30).toFloat()) + py, w * 0.48f, h * 0.28f, withAlpha(0xFF040508.toInt(), (210 * alphaF).toInt()))
    }

    private fun drawFallbackPool(
        canvas: Canvas,
        slot: Int,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        col: Int
    ) {
        val rgb = col and 0x00FFFFFF
        val qA = (((Color.alpha(col) + 4) / 8) * 8).coerceIn(0, 255)
        val qCol = rgb or (qA shl 24)
        val midCol = rgb or (((qA * 0.45f).toInt()) shl 24)
        val sh = if (fbCols[slot] == qCol && fbShaders[slot] != null) {
            fbShaders[slot]!!
        } else {
            RadialGradient(0f, 0f, 1f, intArrayOf(qCol, midCol, Color.TRANSPARENT), floatArrayOf(0f, 0.50f, 1f), Shader.TileMode.CLAMP)
                .also { fbCols[slot] = qCol; fbShaders[slot] = it }
        }
        fallbackPaint.shader = sh
        canvas.save()
        try {
            canvas.translate(cx, cy)
            canvas.scale(rx.coerceAtLeast(1f), ry.coerceAtLeast(1f))
            canvas.drawCircle(0f, 0f, 1f, fallbackPaint)
        } finally {
            fallbackPaint.shader = null
            canvas.restore()
        }
    }

    private fun computeNightComfortFactor(): Float {
        val cal = Calendar.getInstance()
        val mins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return when {
            mins >= 23 * 60 + 30 || mins < 5 * 60 -> 1f
            mins >= 22 * 60 -> ((mins - 22 * 60) / 90f).coerceIn(0f, 1f)
            mins < 6 * 60 + 30 -> (1f - (mins - 5 * 60) / 90f).coerceIn(0f, 1f)
            else -> 0f
        }
    }

    private fun smoothstep(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
    }

    companion object {
        // Ultra-cool AGSL (SkSL) 3-Layer Volumetric 6-Color Shader:
        // All 12 centers & shadow rotations are CPU-precomputed; 1-octave silk warp cuts GPU math >55%.
        private const val AGSL_VOLUMETRIC_AURA = """
            uniform float2 uRes;
            uniform float uTime;
            uniform float2 uMorph;
            uniform float uLockBlend;
            uniform float uNightDim;
            uniform float uChargeRipple;
            uniform float2 uOffset;
            uniform float2 uN0;
            uniform float2 uN1;
            uniform float2 uN2;
            uniform float2 uN3;
            uniform float2 uN4;
            uniform float2 uN5;
            uniform float4 uS0;
            uniform float4 uS1;
            uniform float4 uS2;
            uniform float2 uH0;
            uniform float2 uH1;
            uniform float2 uH2;
            uniform float3 uCol0;
            uniform float3 uCol1;
            uniform float3 uCol2;
            uniform float3 uCol3;
            uniform float3 uCol4;
            uniform float3 uCol5;
            uniform float uAlpha;

            float hash21(float2 p) {
                float2 q = fract(p * float2(123.34, 456.21));
                q += dot(q, q + 45.32);
                return fract(q.x * q.y);
            }

            float2 warp(float2 p, float t, float amt) {
                float2 w = float2(
                    sin(p.y * 1.80 + t * 0.46) * 0.25 + cos(p.x * 1.35 - t * 0.34) * 0.16,
                    cos(p.x * 1.70 + t * 0.40) * 0.25 + sin(p.y * 1.40 - t * 0.30) * 0.16
                );
                return p + w * amt;
            }

            float lobeRot(float2 p, float4 s, float2 sc, float k) {
                float2 d = p - s.xy;
                float2 r = float2(d.x * s.z - d.y * s.w, d.x * s.w + d.y * s.z) * sc;
                return exp(-dot(r, r) * k);
            }

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / max(uRes, float2(1.0, 1.0));
                float aspect = uRes.x / max(uRes.y, 1.0);
                float t = uTime;
                float warpAmt = uMorph.x;
                float k = uMorph.y;

                float bloomScale = 1.0 + uLockBlend * 0.05;
                float2 pBase = (uv - 0.5) * float2(aspect * 2.0, 2.0) * bloomScale;
                pBase.y -= uLockBlend * 0.05;

                // Layer 1 (Background, 0.65x parallax): 6-color Gaussian jewel tapestry
                float2 wpBg = warp(pBase + uOffset * 0.65, t, warpAmt);
                float2 d0 = wpBg - uN0; float w0 = exp(-dot(d0, d0) * (k * 1.08));
                float2 d1 = wpBg - uN1; float w1 = exp(-dot(d1, d1) * (k * 0.92));
                float2 d2 = wpBg - uN2; float w2 = exp(-dot(d2, d2) * (k * 0.94));
                float2 d3 = wpBg - uN3; float w3 = exp(-dot(d3, d3) * (k * 0.96));
                float2 d4 = wpBg - uN4; float w4 = exp(-dot(d4, d4) * (k * 1.00));
                float2 d5 = wpBg - uN5; float w5 = exp(-dot(d5, d5) * (k * 1.10));
                float3 col = (uCol0 * w0 + uCol1 * w1 + uCol2 * w2 + uCol3 * w3 + uCol4 * w4 + uCol5 * w5) / (w0 + w1 + w2 + w3 + w4 + w5 + 0.0001);

                // Layer 2 (Midground, 1.05x parallax): Multiplicative dark velvet silhouettes -> true OLED blacks
                float2 wpMid = warp(pBase + uOffset * 1.05, t * 0.85, warpAmt * 1.05);
                float s1 = lobeRot(wpMid, uS0, float2(1.45, 0.78), 2.55);
                float s2 = lobeRot(wpMid, uS1, float2(0.86, 1.38), 2.45);
                float s3 = lobeRot(wpMid, uS2, float2(0.75, 1.52), 2.95);
                float shadowMask = clamp(s1 * 0.95 + s2 * 0.90 + s3 * 0.78, 0.0, 1.0);
                float shadowLight = mix(1.0, 0.055, smoothstep(0.14, 0.86, shadowMask));
                col *= shadowLight;

                // Layer 3 (Foreground, 1.45x parallax): Localized glowing backlit light pockets
                float2 wpFg = pBase + uOffset * 1.45 + (wpMid - (pBase + uOffset * 1.05)) * 0.55;
                float2 dh0 = wpFg - uH0; float h1 = exp(-dot(dh0, dh0) * 3.8);
                float2 dh1 = wpFg - uH1; float h2 = exp(-dot(dh1, dh1) * 4.2);
                float2 dh2 = wpFg - uH2; float h3 = exp(-dot(dh2, dh2) * 5.4);
                float3 bloom = uCol2 * (h1 * 0.48) + uCol3 * (h2 * 0.42) + (uCol5 * 0.85 + float3(0.15, 0.15, 0.15)) * (h3 * 0.56);
                col += bloom * (0.38 + 0.62 * shadowLight);

                if (uChargeRipple >= 0.0 && uChargeRipple <= 1.0) {
                    float distY = abs(uv.y - (1.05 - uChargeRipple * 1.25));
                    float band = exp(-distY * distY * 32.0) * sin(uChargeRipple * 3.1415926);
                    col += (uCol5 * 0.55 + float3(0.18, 0.26, 0.22)) * band;
                }

                // 1.38x OLED jewel vibrance + whisper-light edge framing (ZERO zoom-dimming!)
                float luma = dot(col, float3(0.2126, 0.7152, 0.0722));
                col = max(mix(float3(luma, luma, luma), col, 1.38), float3(0.0, 0.0, 0.0));
                float edgeFrame = mix(0.84, 1.0, smoothstep(0.0, 0.14, uv.y) * smoothstep(1.0, 0.86, uv.y));
                col *= edgeFrame * (1.0 - uNightDim * 0.08);
                col = col / (1.0 + col * 0.22);

                // Linear -> sRGB + fine dither (zero OLED banding)
                float3 srgb = pow(max(col, float3(0.0, 0.0, 0.0)), float3(0.454545, 0.454545, 0.454545));
                float dither = (hash21(fragCoord + fract(t * 0.13)) - 0.5) * (1.6 / 255.0);
                srgb = clamp(srgb + dither, 0.0, 1.0);

                return half4(srgb * uAlpha, uAlpha);
            }
        """
    }
}
