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
import kotlin.math.cos
import kotlin.math.sin

/**
 * Resolution-independent 8K-quality GPU Fluid Glass Engine (AGSL RuntimeShader on API 33+,
 * with zero-allocation Canvas fallback on API 31-32 or software canvases).
 *
 * Fully automated aesthetic:
 * - Large, sweeping, macro-blurred luminous silk & glass fields (matching the glowing
 *   richness of blurred album art — never dark or blotchy).
 * - Automatically alternates between curated masterpiece palettes & infinite OKLCH
 *   harmonies, seamlessly inherits paused music's vibrant colors, gently morphs across
 *   5 serene macro-fluid compositions, responds to home swipes & phone tilt, softens
 *   for late-night OLED comfort, and emits a warm ripple on charger connect.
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

    // Start on Saffron Ember (warm radiant glow immediately on first frame)
    private var curCol0 = 0xFF3D1105.toInt()
    private var curCol1 = 0xFFA82C0B.toInt()
    private var curCol2 = 0xFFF25C0C.toInt()
    private var curCol3 = 0xFFFFAB5E.toInt()

    private val lin0 = FloatArray(3)
    private val lin1 = FloatArray(3)
    private val lin2 = FloatArray(3)
    private val lin3 = FloatArray(3)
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
    private var manualBlendT = 1f

    // Fallback cached radial shaders for API 31-32 / software canvas
    private var fbColA = 0
    private var fbShA: RadialGradient? = null
    private var fbColB = 0
    private var fbShB: RadialGradient? = null
    private var fbColC = 0
    private var fbShC: RadialGradient? = null

    fun currentPrimaryColor(): Int = curCol2
    fun currentSecondaryColor(): Int = curCol1
    fun currentAccentColor(): Int = curCol3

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
        unlockNudgeOffset += 7.5
        colorDriftSec += 22.0
    }

    fun isActivelyAnimatingExtra(): Boolean {
        return chargeRippleActive || manualBlendT < 0.995f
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

        // Smoothly damp fluid velocity as One UI zooms/blurs (zero abrupt freeze)
        val zoomEase = (1f - zoomAmount.coerceIn(0f, 1f) * 0.85f).coerceIn(0.14f, 1f)
        fluidPhase = (fluidPhase + dt.toDouble() * 0.22 * zoomEase) % 100000.0
        colorDriftSec += dt.toDouble()
        gallerySec += dt.toDouble()

        val pageBlend = 1f - kotlin.math.exp(-dt * 9.5f)
        smoothPageOffset += (targetPageOffset - smoothPageOffset) * pageBlend

        val tiltBlend = 1f - kotlin.math.exp(-dt * 5.0f)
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
                manualBlendT = 0f
            }
            lastShuffleSeed = config.paletteShuffleSeed
        }
        if (manualBlendT < 1f) {
            manualBlendT = (manualBlendT + dt / 1.1f).coerceIn(0f, 1f)
        }

        // Smoothly drift away from the last paused song's colors over ~12 minutes
        if (songSoulDecayActive && songSoulWeight > 0f) {
            songSoulWeight = (songSoulWeight - dt / 720f).coerceAtLeast(0f)
            if (songSoulWeight <= 0.001f) {
                songSoulWeight = 0f
                songSoulDecayActive = false
                songSoulPalette = null
            }
        }

        updateTargetColors(config)
    }

    private fun paletteForAutoStep(stepIdx: Int): AuraPalette {
        // Seamlessly weave curated masterpiece palettes (even steps) with infinite OKLCH harmonies (odd steps)
        return if ((stepIdx and 1) == 0) {
            AuraPaletteEngine.curatedAt(stepIdx / 2)
        } else {
            AuraPaletteEngine.generateHarmonicPalette(stepIdx)
        }
    }

    private fun updateTargetColors(config: AuraConfig) {
        // Continuous autonomous flow: ~45 seconds per luminous color mood
        val flowPos = colorDriftSec / 45.0 + config.paletteShuffleSeed
        val idxA = kotlin.math.floor(flowPos).toInt()
        val frac = smoothstep((flowPos - idxA).toFloat())
        val pA = paletteForAutoStep(idxA)
        val pB = paletteForAutoStep(idxA + 1)

        val base0 = AuraPaletteEngine.lerpOklab(pA.darkBase, pB.darkBase, frac, labScratchA, labScratchB)
        val base1 = AuraPaletteEngine.lerpOklab(pA.midShadow, pB.midShadow, frac, labScratchA, labScratchB)
        val base2 = AuraPaletteEngine.lerpOklab(pA.primaryGlow, pB.primaryGlow, frac, labScratchA, labScratchB)
        val base3 = AuraPaletteEngine.lerpOklab(pA.accentHighlight, pB.accentHighlight, frac, labScratchA, labScratchB)

        val soul = songSoulPalette
        val sW = if (soul != null) smoothstep(songSoulWeight) else 0f
        val target0 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(base0, soul.darkBase, sW, labScratchA, labScratchB) else base0
        val target1 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(base1, soul.midShadow, sW, labScratchA, labScratchB) else base1
        val target2 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(base2, soul.primaryGlow, sW, labScratchA, labScratchB) else base2
        val target3 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(base3, soul.accentHighlight, sW, labScratchA, labScratchB) else base3

        if (manualBlendT < 0.999f) {
            val e = smoothstep(manualBlendT)
            curCol0 = AuraPaletteEngine.lerpOklab(manualBlendFrom0, target0, e, labScratchA, labScratchB)
            curCol1 = AuraPaletteEngine.lerpOklab(manualBlendFrom1, target1, e, labScratchA, labScratchB)
            curCol2 = AuraPaletteEngine.lerpOklab(manualBlendFrom2, target2, e, labScratchA, labScratchB)
            curCol3 = AuraPaletteEngine.lerpOklab(manualBlendFrom3, target3, e, labScratchA, labScratchB)
        } else {
            curCol0 = target0
            curCol1 = target1
            curCol2 = target2
            curCol3 = target3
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

        // Gentle late-night OLED comfort (subtle 14% softening after 11 PM, never dull)
        val nightDim = computeNightComfortFactor()

        // Automated Living Gallery: spends ~75s per macro-fluid texture, then smoothly morphs over 14s
        val cycle = ((gallerySec / 75.0) + config.paletteShuffleSeed * 0.35) % 5.0
        val idxA = cycle.toInt().coerceIn(0, 4)
        val idxB = (idxA + 1) % 5
        val local = (cycle - idxA).toFloat()
        val styleA = idxA.toFloat()
        val styleB = idxB.toFloat()
        val styleMix = if (local > 0.81f) smoothstep((local - 0.81f) / 0.19f) else 0f

        val sh = ensureShaderIfSupported(canvas)
        if (sh != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AuraPaletteEngine.argbToLinearRgb(curCol0, lin0)
            AuraPaletteEngine.argbToLinearRgb(curCol1, lin1)
            AuraPaletteEngine.argbToLinearRgb(curCol2, lin2)
            AuraPaletteEngine.argbToLinearRgb(curCol3, lin3)

            sh.setFloatUniform("uRes", width.toFloat(), height.toFloat())
            sh.setFloatUniform("uTime", (fluidPhase + unlockNudgeOffset).toFloat())
            sh.setFloatUniform("uStyleA", styleA)
            sh.setFloatUniform("uStyleB", styleB)
            sh.setFloatUniform("uStyleMix", styleMix)
            sh.setFloatUniform("uLockBlend", lockBlend.coerceIn(0f, 1f))
            sh.setFloatUniform("uZoom", zoomAmount.coerceIn(0f, 1f))
            sh.setFloatUniform("uNightDim", nightDim)
            sh.setFloatUniform("uChargeRipple", if (chargeRippleActive) chargeRippleProgress else -1f)
            sh.setFloatUniform("uOffset", smoothPageOffset * 0.24f + smoothTiltX * 0.08f, smoothTiltY * 0.07f)
            sh.setFloatUniform("uCol0", lin0[0], lin0[1], lin0[2])
            sh.setFloatUniform("uCol1", lin1[0], lin1[1], lin1[2])
            sh.setFloatUniform("uCol2", lin2[0], lin2[1], lin2[2])
            sh.setFloatUniform("uCol3", lin3[0], lin3[1], lin3[2])
            sh.setFloatUniform("uAlpha", (masterAlpha / 255f).coerceIn(0f, 1f))

            shaderPaint.shader = sh
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shaderPaint)
            shaderPaint.shader = null
        } else {
            drawFallbackCanvas(canvas, width, height, lockBlend, zoomAmount, nightDim, masterAlpha)
        }
    }

    private fun ensureShaderIfSupported(canvas: Canvas): RuntimeShader? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !canvas.isHardwareAccelerated) {
            return null
        }
        if (!shaderInitAttempted) {
            shaderInitAttempted = true
            runtimeShader = try {
                RuntimeShader(AGSL_LUMINOUS_AURA)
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
        zoomAmount: Float,
        nightDim: Float,
        masterAlpha: Int
    ) {
        val alphaF = (masterAlpha / 255f).coerceIn(0f, 1f) * (1f - nightDim * 0.14f) * (1f - zoomAmount * 0.06f)
        fallbackPaint.shader = null
        fallbackPaint.color = curCol1
        fallbackPaint.alpha = masterAlpha
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fallbackPaint)

        val t = fluidPhase + unlockNudgeOffset
        val pxOff = (smoothPageOffset * 0.12f + smoothTiltX * 0.05f) * w
        val pyOff = (smoothTiltY * 0.04f + lockBlend * 0.03f) * h

        val cx1 = w * (0.42f + 0.28f * sin(t * 0.72).toFloat()) + pxOff
        val cy1 = h * (0.36f + 0.18f * cos(t * 0.56 * 1.414).toFloat()) + pyOff
        val cx2 = w * (0.58f - 0.26f * cos(t * 0.64 * 1.618).toFloat()) + pxOff * 1.3f
        val cy2 = h * (0.64f + 0.16f * sin(t * 0.52).toFloat()) + pyOff
        val cx3 = w * (0.50f + 0.22f * sin(t * 0.48 * 1.618 + 1.2).toFloat()) + pxOff * 1.6f
        val cy3 = h * (0.48f - 0.18f * cos(t * 0.62 + 0.7).toFloat()) + pyOff

        drawFallbackPool(canvas, 0, cx1, cy1, w * 0.88f, h * 0.54f, withAlpha(curCol2, (235 * alphaF).toInt()))
        drawFallbackPool(canvas, 1, cx2, cy2, w * 0.76f, h * 0.48f, withAlpha(curCol0, (175 * alphaF).toInt()))
        drawFallbackPool(canvas, 2, cx3, cy3, w * 0.64f, h * 0.38f, withAlpha(curCol3, (190 * alphaF).toInt()))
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
        val midCol = rgb or (((qA * 0.48f).toInt()) shl 24)
        val sh = when (slot) {
            0 -> if (fbColA == qCol && fbShA != null) fbShA!! else {
                RadialGradient(0f, 0f, 1f, intArrayOf(qCol, midCol, Color.TRANSPARENT), floatArrayOf(0f, 0.54f, 1f), Shader.TileMode.CLAMP)
                    .also { fbColA = qCol; fbShA = it }
            }
            1 -> if (fbColB == qCol && fbShB != null) fbShB!! else {
                RadialGradient(0f, 0f, 1f, intArrayOf(qCol, midCol, Color.TRANSPARENT), floatArrayOf(0f, 0.54f, 1f), Shader.TileMode.CLAMP)
                    .also { fbColB = qCol; fbShB = it }
            }
            else -> if (fbColC == qCol && fbShC != null) fbShC!! else {
                RadialGradient(0f, 0f, 1f, intArrayOf(qCol, midCol, Color.TRANSPARENT), floatArrayOf(0f, 0.54f, 1f), Shader.TileMode.CLAMP)
                    .also { fbColC = qCol; fbShC = it }
            }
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
            mins >= 23 * 60 || mins < 5 * 60 -> 1f
            mins >= 21 * 60 + 30 -> ((mins - (21 * 60 + 30)) / 90f).coerceIn(0f, 1f)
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
        // AGSL (SkSL) Macro-Silk 8K Liquid Glass Shader (Android 13+ / API 33+)
        // Engineered for huge, sweeping, ultra-smooth luminous blurred-glass forms
        // with zero small-scale muddy blotches and zero OLED banding.
        private const val AGSL_LUMINOUS_AURA = """
            uniform float2 uRes;
            uniform float uTime;
            uniform float uStyleA;
            uniform float uStyleB;
            uniform float uStyleMix;
            uniform float uLockBlend;
            uniform float uZoom;
            uniform float uNightDim;
            uniform float uChargeRipple;
            uniform float2 uOffset;
            uniform float3 uCol0;
            uniform float3 uCol1;
            uniform float3 uCol2;
            uniform float3 uCol3;
            uniform float uAlpha;

            float hash21(float2 p) {
                p = fract(p * float2(123.34, 456.21));
                p += dot(p, p + 45.32);
                return fract(p.x * p.y);
            }

            // Smooth low-frequency organic fluid warp (silky liquid glass, never noisy mud)
            float2 silkWarp(float2 p, float t) {
                float2 w1 = float2(
                    sin(p.y * 1.45 + t * 0.55) * 0.34 + cos(p.x * 1.15 - t * 0.41) * 0.22,
                    cos(p.x * 1.35 + t * 0.48) * 0.34 + sin(p.y * 1.25 - t * 0.37) * 0.22
                );
                float2 p2 = p + w1 * 0.65;
                float2 w2 = float2(
                    sin(p2.y * 1.95 - t * 0.38 + 1.3) * 0.18,
                    cos(p2.x * 1.85 + t * 0.33 + 2.1) * 0.18
                );
                return p + w1 + w2;
            }

            // Returns linear RGB color for each of the 5 luminous macro-fluid textures
            float3 evalStyleColor(float styleId, float2 p, float t) {
                if (styleId < 0.5) {
                    // 0: Liquid Glass Velvet — sweeping radiant primary lobes + sculptural shadow depth
                    float2 wp = silkWarp(p * 0.85, t);
                    float2 cPri1 = float2(sin(t * 0.42) * 0.52, cos(t * 0.35 * 1.414) * 0.58);
                    float2 cPri2 = float2(cos(t * 0.37 * 1.618) * 0.56, sin(t * 0.44 + 1.2) * 0.54);
                    float2 cAcc  = float2(-sin(t * 0.33 * 1.618 + 0.8) * 0.46, cos(t * 0.39 + 2.1) * 0.48);
                    float2 cShad = float2(cos(t * 0.29 + 2.4) * 0.42, sin(t * 0.31 * 1.414 + 0.7) * 0.46);

                    float gPri1 = exp(-dot(wp - cPri1, wp - cPri1) * 0.85);
                    float gPri2 = exp(-dot(wp - cPri2, wp - cPri2) * 0.95);
                    float gAcc  = exp(-dot(wp - cAcc,  wp - cAcc)  * 1.35);
                    float gShad = exp(-dot(wp - cShad, wp - cShad) * 1.15);

                    float3 col = mix(uCol0, uCol1, clamp(0.42 + 0.58 * (gPri1 + gPri2) * 0.65, 0.0, 1.0));
                    col = mix(col, uCol2, clamp(gPri1 * 0.78 + gPri2 * 0.62, 0.0, 1.0));
                    col = mix(col, uCol0 * 0.72, clamp(gShad * 0.48, 0.0, 0.52));
                    col += uCol3 * (gAcc * 0.58 + gPri1 * gPri2 * 0.32);
                    return col;
                } else if (styleId < 1.5) {
                    // 1: Silk Aurora Waves — wide luminous backlit satin curtains
                    float2 wp = silkWarp(p * 0.78, t * 0.9);
                    float wave1 = sin(wp.x * 1.75 + wp.y * 0.75 + t * 0.52);
                    float wave2 = cos(wp.x * 1.35 - wp.y * 1.15 - t * 0.44);
                    float silk1 = exp(-wave1 * wave1 * 1.35);
                    float silk2 = exp(-wave2 * wave2 * 1.55);
                    float glow = smoothstep(-0.8, 0.9, sin(wp.y * 1.2 + t * 0.35));

                    float3 col = mix(uCol0, uCol1, 0.45 + 0.45 * glow);
                    col = mix(col, uCol2, clamp(silk1 * 0.85 + silk2 * 0.45, 0.0, 1.0));
                    col += uCol3 * clamp(silk1 * silk2 * 0.85 + silk2 * 0.32, 0.0, 0.95);
                    return col;
                } else if (styleId < 2.5) {
                    // 2: Radiant Bokeh Mist — oversized creamy out-of-focus luminous orbs
                    float2 wp = p + float2(sin(p.y * 1.1 + t * 0.35), cos(p.x * 1.1 - t * 0.31)) * 0.16;
                    float2 b1 = float2(sin(t * 0.46) * 0.48, cos(t * 0.38 * 1.414) * 0.55);
                    float2 b2 = float2(cos(t * 0.39 * 1.618) * 0.52, sin(t * 0.43 + 1.5) * 0.48);
                    float2 b3 = float2(sin(t * 0.34 * 1.618 + 2.2) * 0.44, -cos(t * 0.47 + 0.9) * 0.52);
                    float2 b4 = float2(-cos(t * 0.31 + 0.5) * 0.50, sin(t * 0.35 * 1.414 + 2.5) * 0.42);

                    float o1 = exp(-dot(wp - b1, wp - b1) * 1.25);
                    float o2 = exp(-dot(wp - b2, wp - b2) * 1.45);
                    float o3 = exp(-dot(wp - b3, wp - b3) * 1.75);
                    float o4 = exp(-dot(wp - b4, wp - b4) * 1.10);

                    float3 col = mix(uCol0, uCol1, clamp(0.38 + o4 * 0.72 + o1 * 0.35, 0.0, 1.0));
                    col = mix(col, uCol2, clamp(o1 * 0.82 + o2 * 0.74, 0.0, 1.0));
                    col += uCol3 * clamp(o3 * 0.68 + o1 * o2 * 0.45, 0.0, 1.0);
                    return col;
                } else if (styleId < 3.5) {
                    // 3: Prismatic Satin Flow — broad diagonal iridescent light ribbons
                    float2 wp = silkWarp(p * 0.82, t * 0.85);
                    float diag = wp.x * 0.78 + wp.y * 0.62;
                    float bandA = 0.5 + 0.5 * sin(diag * 2.15 + t * 0.48);
                    float bandB = 0.5 + 0.5 * cos((wp.x * 0.55 - wp.y * 0.85) * 1.85 - t * 0.39);
                    float sv = sin(diag * 1.65 + t * 0.42);
                    float sheen = exp(-(sv * sv) * 3.2);

                    float3 col = mix(uCol0, uCol1, smoothstep(0.12, 0.88, bandA));
                    col = mix(col, uCol2, smoothstep(0.18, 0.92, bandB * 0.75 + bandA * 0.35));
                    col += uCol3 * (sheen * 0.56);
                    return col;
                } else {
                    // 4: Luminous Halo Bloom — expansive breathing jewel centerpiece
                    float2 wp = silkWarp(p * 0.75, t * 0.78);
                    float breath = 0.92 + 0.10 * sin(t * 0.65);
                    float r2 = dot(wp * float2(1.05, 0.72), wp * float2(1.05, 0.72));
                    float halo = exp(-r2 * (0.95 / breath));
                    float core = exp(-r2 * (2.35 / breath));
                    float rd = sqrt(max(r2, 0.001)) - 0.68;
                    float rim  = exp(-(rd * rd) * 4.5);

                    float3 col = mix(uCol0, uCol1, clamp(0.32 + halo * 0.78, 0.0, 1.0));
                    col = mix(col, uCol2, clamp(halo * 0.72 + rim * 0.42, 0.0, 1.0));
                    col += uCol3 * clamp(core * 0.68 + rim * 0.30, 0.0, 1.0);
                    return col;
                }
            }

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / max(uRes, float2(1.0, 1.0));
                float aspect = uRes.x / max(uRes.y, 1.0);

                float bloomScale = 1.0 + uLockBlend * 0.06 + uZoom * 0.04;
                float2 p = (uv - 0.5) * float2(aspect * 2.0, 2.0) * bloomScale;
                p.y -= uLockBlend * 0.07;
                p += uOffset;

                float3 col = evalStyleColor(uStyleA, p, uTime);
                if (uStyleMix > 0.001) {
                    float3 colB = evalStyleColor(uStyleB, p, uTime);
                    col = mix(col, colB, uStyleMix);
                }

                // Tasteful luminous warmth ripple when plugging in charger
                if (uChargeRipple >= 0.0 && uChargeRipple <= 1.0) {
                    float waveY = 1.05 - uChargeRipple * 1.25;
                    float distY = abs(uv.y - waveY);
                    float band = exp(-distY * distY * 32.0) * sin(uChargeRipple * 3.1415926);
                    col += (uCol3 * 0.55 + float3(0.20, 0.28, 0.24)) * band;
                }

                // Gentle status-bar & dock contrast cushion (keeps icons legible without killing glow)
                float topGuard = smoothstep(0.0, 0.16, uv.y);
                float botGuard = smoothstep(1.0, 0.84, uv.y);
                float edgeSoft = mix(0.86, 1.0, topGuard * botGuard);
                float lockTop = mix(1.0, mix(0.82, 1.0, smoothstep(0.0, 0.34, uv.y)), uLockBlend);
                col *= edgeSoft * lockTop;

                // Subtle night comfort & One UI zoom comfort
                col *= (1.0 - uNightDim * 0.14) * (1.0 - uZoom * 0.06);

                // Gentle highlight rolloff preserving vivid jewel saturation
                col = col / (1.0 + col * 0.16);

                // Linear -> sRGB
                float3 srgb = pow(max(col, float3(0.0)), float3(1.0 / 2.2));

                // Fine per-pixel triangular dither (eliminates 100% of OLED color banding)
                float nA = hash21(fragCoord + fract(uTime * 0.13));
                float nB = hash21(fragCoord * 1.13 + float2(31.7, 17.3) - fract(uTime * 0.11));
                float triDither = (nA + nB - 1.0) * (1.25 / 255.0);
                srgb = clamp(srgb + triDither, 0.0, 1.0);

                return half4(srgb * uAlpha, uAlpha);
            }
        """
    }
}
