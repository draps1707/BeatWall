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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Resolution-independent 8K-quality GPU Fluid Engine (AGSL RuntimeShader on API 33+,
 * with zero-allocation Canvas fallback on API 31-32 or software canvases).
 *
 * Renders 5 slow, vibrant, OLED-safe organic visual styles with seamless Living Gallery
 * morphing, OKLab color transitions, home-page parallax, subtle tilt shimmer,
 * Lock<->Home unlock bloom, smooth zoom comfort, charging ripple, and per-pixel
 * triangular film-grain dithering to completely eliminate OLED banding.
 */
class LuminousAuraEngine {

    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

    // Lazily created on API 33+ (never crashes on API 31-32)
    private var runtimeShader: RuntimeShader? = null
    private var shaderInitAttempted = false

    // Continuous simulation clocks (zero float precision loss across weeks of uptime)
    private var fluidPhase = 0.0
    private var colorDriftSec = 0.0
    private var gallerySec = 0.0
    private var unlockNudgeOffset = 0.0

    // Charging luminous warmth ripple (0 = inactive, 0..1 = active wave rising from bottom)
    private var chargeRippleActive = false
    private var chargeRippleProgress = 0f

    // Song-soul inheritance state
    private var songSoulPalette: AuraPalette? = null
    private var songSoulWeight = 0f // 1f = full song colors, decays smoothly back to normal over ~20 min
    private var songSoulDecayActive = false

    // Smoothly interpolated live 4-color palette (ARGB + linear RGB buffers, zero alloc/frame)
    private var curCol0 = 0xFF1A0904.toInt()
    private var curCol1 = 0xFF6B1E08.toInt()
    private var curCol2 = 0xFFD94A0A.toInt()
    private var curCol3 = 0xFFFF8C42.toInt()

    private val lin0 = FloatArray(3)
    private val lin1 = FloatArray(3)
    private val lin2 = FloatArray(3)
    private val lin3 = FloatArray(3)
    private val labScratchA = FloatArray(3)
    private val labScratchB = FloatArray(3)

    // Spring-smoothed interactive offsets (home swipe parallax + tilt shimmer)
    private var smoothPageOffset = 0f
    private var smoothTiltX = 0f
    private var smoothTiltY = 0f

    // Track shuffle seed changes for smooth manual jump transitions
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

    fun triggerChargingRipple() {
        chargeRippleActive = true
        chargeRippleProgress = 0f
    }

    /**
     * Called while music is playing so the Aura remembers the song's exact color soul.
     */
    fun seedFromMusicArt(art: ProcessedArt) {
        songSoulPalette = AuraPaletteEngine.fromProcessedArt(art)
        songSoulWeight = 1f
        songSoulDecayActive = false
    }

    /**
     * Called when music pauses/stops and transitions back to idle Aura.
     */
    fun beginSongSoulRelease() {
        if (songSoulPalette != null) {
            songSoulDecayActive = true
        }
    }

    /**
     * Subtly evolves composition angle & color drift when waking after screen was off > 90s.
     */
    fun nudgeFreshOnUnlock() {
        unlockNudgeOffset += 11.5
        colorDriftSec += 18.0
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

        // Smoothly damp fluid motion as One UI zooms/blurs for app launch or shade pull (zero abrupt freeze)
        val zoomEase = (1f - zoomAmount.coerceIn(0f, 1f) * 0.85f).coerceIn(0.12f, 1f)
        val speedMul = config.speed.multiplier * zoomEase

        fluidPhase = (fluidPhase + dt.toDouble() * 0.16 * speedMul) % 100000.0
        colorDriftSec += dt.toDouble() * (0.55 + 0.45 * config.speed.multiplier)
        gallerySec += dt.toDouble()

        // Critically-smooth page parallax & tilt tracking
        val pageBlend = 1f - kotlin.math.exp(-dt * 9.5f)
        smoothPageOffset += (targetPageOffset - smoothPageOffset) * pageBlend

        val tiltBlend = 1f - kotlin.math.exp(-dt * 5.0f)
        val tX = if (config.tiltShimmer) targetTiltX.coerceIn(-1f, 1f) else 0f
        val tY = if (config.tiltShimmer) targetTiltY.coerceIn(-1f, 1f) else 0f
        smoothTiltX += (tX - smoothTiltX) * tiltBlend
        smoothTiltY += (tY - smoothTiltY) * tiltBlend

        // Charging ripple progression (~2.2s smooth rise from bottom)
        if (chargeRippleActive) {
            chargeRippleProgress += dt / 2.2f
            if (chargeRippleProgress >= 1f) {
                chargeRippleActive = false
                chargeRippleProgress = 0f
            }
        }

        // Handle manual shuffle or palette switch with silky 1.1s OKLab blend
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

        // Gradual 20-minute decay of inherited song colors back into autonomous flow
        if (songSoulDecayActive && songSoulWeight > 0f) {
            songSoulWeight = (songSoulWeight - dt / 1200f).coerceAtLeast(0f)
            if (songSoulWeight <= 0.001f) {
                songSoulWeight = 0f
                songSoulDecayActive = false
                songSoulPalette = null
            }
        }

        updateTargetColors(config)
    }

    private fun updateTargetColors(config: AuraConfig) {
        val target0: Int
        val target1: Int
        val target2: Int
        val target3: Int

        when (config.colorMode) {
            AuraColorMode.FIXED_PALETTE -> {
                val pal = AuraPaletteEngine.curatedAt(config.pinnedPaletteIndex)
                target0 = pal.darkBase
                target1 = pal.midShadow
                target2 = pal.primaryGlow
                target3 = pal.accentHighlight
            }
            AuraColorMode.CURATED_FLOW -> {
                // Smoothly morphs through all 30 curated palettes (~55s per masterpiece)
                val flowPos = colorDriftSec / 55.0 + config.paletteShuffleSeed
                val idxA = kotlin.math.floor(flowPos).toInt()
                val frac = smoothstep((flowPos - idxA).toFloat())
                val pA = AuraPaletteEngine.curatedAt(idxA)
                val pB = AuraPaletteEngine.curatedAt(idxA + 1)
                target0 = AuraPaletteEngine.lerpOklab(pA.darkBase, pB.darkBase, frac, labScratchA, labScratchB)
                target1 = AuraPaletteEngine.lerpOklab(pA.midShadow, pB.midShadow, frac, labScratchA, labScratchB)
                target2 = AuraPaletteEngine.lerpOklab(pA.primaryGlow, pB.primaryGlow, frac, labScratchA, labScratchB)
                target3 = AuraPaletteEngine.lerpOklab(pA.accentHighlight, pB.accentHighlight, frac, labScratchA, labScratchB)
            }
            AuraColorMode.ENDLESS_HARMONY -> {
                // Infinite golden-angle OKLCH harmony progression (~50s per harmonic shift)
                val flowPos = colorDriftSec / 50.0 + config.paletteShuffleSeed
                val idxA = kotlin.math.floor(flowPos).toInt()
                val frac = smoothstep((flowPos - idxA).toFloat())
                val pA = AuraPaletteEngine.generateHarmonicPalette(idxA)
                val pB = AuraPaletteEngine.generateHarmonicPalette(idxA + 1)
                target0 = AuraPaletteEngine.lerpOklab(pA.darkBase, pB.darkBase, frac, labScratchA, labScratchB)
                target1 = AuraPaletteEngine.lerpOklab(pA.midShadow, pB.midShadow, frac, labScratchA, labScratchB)
                target2 = AuraPaletteEngine.lerpOklab(pA.primaryGlow, pB.primaryGlow, frac, labScratchA, labScratchB)
                target3 = AuraPaletteEngine.lerpOklab(pA.accentHighlight, pB.accentHighlight, frac, labScratchA, labScratchB)
            }
        }

        // Optional Song-Soul Inheritance blending
        val soul = if (config.inheritSongPalette) songSoulPalette else null
        val sW = if (soul != null) smoothstep(songSoulWeight) else 0f
        val blended0 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(target0, soul.darkBase, sW, labScratchA, labScratchB) else target0
        val blended1 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(target1, soul.midShadow, sW, labScratchA, labScratchB) else target1
        val blended2 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(target2, soul.primaryGlow, sW, labScratchA, labScratchB) else target2
        val blended3 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(target3, soul.accentHighlight, sW, labScratchA, labScratchB) else target3

        if (manualBlendT < 0.999f) {
            val e = smoothstep(manualBlendT)
            curCol0 = AuraPaletteEngine.lerpOklab(manualBlendFrom0, blended0, e, labScratchA, labScratchB)
            curCol1 = AuraPaletteEngine.lerpOklab(manualBlendFrom1, blended1, e, labScratchA, labScratchB)
            curCol2 = AuraPaletteEngine.lerpOklab(manualBlendFrom2, blended2, e, labScratchA, labScratchB)
            curCol3 = AuraPaletteEngine.lerpOklab(manualBlendFrom3, blended3, e, labScratchA, labScratchB)
        } else {
            curCol0 = blended0
            curCol1 = blended1
            curCol2 = blended2
            curCol3 = blended3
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

        // Night OLED Comfort guard (gently deepens luminance between 22:00 and 05:30)
        val nightDim = if (config.circadianComfort) computeNightComfortFactor() else 0f

        // Compute style indices & Living Gallery morph blend
        val styleA: Float
        val styleB: Float
        val styleMix: Float
        if (config.style == AuraStyle.LIVING_GALLERY) {
            // Spends ~90 seconds per texture, then smoothly morphs over 12 seconds
            val cycle = (gallerySec / 90.0) % 5.0
            val idxA = cycle.toInt().coerceIn(0, 4)
            val idxB = (idxA + 1) % 5
            val local = (cycle - idxA).toFloat()
            styleA = idxA.toFloat()
            styleB = idxB.toFloat()
            styleMix = if (local > 0.86f) smoothstep((local - 0.86f) / 0.14f) else 0f
        } else {
            val s = (config.style.id - 1).coerceIn(0, 4).toFloat()
            styleA = s
            styleB = s
            styleMix = 0f
        }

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
            sh.setFloatUniform("uChargeRipple", if (chargeRippleActive && config.chargingRipple) chargeRippleProgress else -1f)
            sh.setFloatUniform("uOffset", smoothPageOffset * 0.22f + smoothTiltX * 0.08f, smoothTiltY * 0.07f)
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
        val alphaF = (masterAlpha / 255f).coerceIn(0f, 1f) * (1f - nightDim * 0.22f) * (1f - zoomAmount * 0.08f)
        fallbackPaint.shader = null
        fallbackPaint.color = curCol0
        fallbackPaint.alpha = masterAlpha
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fallbackPaint)

        val t = fluidPhase + unlockNudgeOffset
        val pxOff = (smoothPageOffset * 0.12f + smoothTiltX * 0.05f) * w
        val pyOff = (smoothTiltY * 0.04f + lockBlend * 0.03f) * h

        val cx1 = w * (0.48f + 0.26f * sin(t * 0.85).toFloat()) + pxOff
        val cy1 = h * (0.40f + 0.16f * cos(t * 0.62 * 1.414).toFloat()) + pyOff
        val cx2 = w * (0.52f - 0.24f * cos(t * 0.72 * 1.618).toFloat()) + pxOff * 1.3f
        val cy2 = h * (0.62f + 0.14f * sin(t * 0.58).toFloat()) + pyOff
        val cx3 = w * (0.50f + 0.20f * sin(t * 0.50 * 1.618 + 1.2).toFloat()) + pxOff * 1.6f
        val cy3 = h * (0.48f - 0.18f * cos(t * 0.68 + 0.7).toFloat()) + pyOff

        drawFallbackPool(canvas, 0, cx1, cy1, w * 0.78f, h * 0.48f, withAlpha(curCol1, (215 * alphaF).toInt()))
        drawFallbackPool(canvas, 1, cx2, cy2, w * 0.68f, h * 0.44f, withAlpha(curCol2, (200 * alphaF).toInt()))
        drawFallbackPool(canvas, 2, cx3, cy3, w * 0.52f, h * 0.32f, withAlpha(curCol3, (145 * alphaF).toInt()))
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
        val midCol = rgb or (((qA * 0.42f).toInt()) shl 24)
        val sh = when (slot) {
            0 -> if (fbColA == qCol && fbShA != null) fbShA!! else {
                RadialGradient(0f, 0f, 1f, intArrayOf(qCol, midCol, Color.TRANSPARENT), floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
                    .also { fbColA = qCol; fbShA = it }
            }
            1 -> if (fbColB == qCol && fbShB != null) fbShB!! else {
                RadialGradient(0f, 0f, 1f, intArrayOf(qCol, midCol, Color.TRANSPARENT), floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
                    .also { fbColB = qCol; fbShB = it }
            }
            else -> if (fbColC == qCol && fbShC != null) fbShC!! else {
                RadialGradient(0f, 0f, 1f, intArrayOf(qCol, midCol, Color.TRANSPARENT), floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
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
            mins >= 22 * 60 + 30 || mins < 5 * 60 -> 1f
            mins >= 21 * 60 -> ((mins - 21 * 60) / 90f).coerceIn(0f, 1f)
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
        // AGSL (SkSL) resolution-independent fluid shader for Android 13+ (API 33+)
        // Strict SkSL rules: no 'f' suffixes, constant int loop bounds, premultiplied half4 output.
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

            float vnoise(float2 p) {
                float2 i = floor(p);
                float2 f = fract(p);
                float2 u = f * f * (3.0 - 2.0 * f);
                float a = hash21(i);
                float b = hash21(i + float2(1.0, 0.0));
                float c = hash21(i + float2(0.0, 1.0));
                float d = hash21(i + float2(1.0, 1.0));
                return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
            }

            float fbm3(float2 p) {
                float v = 0.0;
                float amp = 0.52;
                mat2 rot = mat2(0.80, -0.60, 0.60, 0.80);
                for (int i = 0; i < 3; i++) {
                    v += amp * vnoise(p);
                    p = rot * p * 1.92 + float2(17.3, 9.2);
                    amp *= 0.50;
                }
                return v;
            }

            // Evaluates a single visual style returning (wMid, wPrimary, wAccent) in [0..1]
            float3 evalStyle(float styleId, float2 p, float t) {
                if (styleId < 0.5) {
                    // 0: Liquid Velvet — asymmetrical organic dark pockets & glowing jewel pools
                    float2 q = float2(
                        fbm3(p * 1.35 + float2(t * 0.55, -t * 0.35)),
                        fbm3(p * 1.35 + float2(-t * 0.42 + 4.2, t * 0.48 + 1.7))
                    );
                    float2 r = float2(
                        fbm3(p * 1.25 + 1.75 * q + float2(1.9, t * 0.28)),
                        fbm3(p * 1.25 + 1.75 * q + float2(8.3 - t * 0.24, 2.8))
                    );
                    float f = fbm3(p * 1.10 + 1.60 * r);
                    float shadowCut = smoothstep(0.20, 0.72, f);
                    float wMid = smoothstep(0.18, 0.75, length(q) * 0.75) * shadowCut;
                    float wPri = smoothstep(0.28, 0.82, f * 0.70 + r.x * 0.45);
                    float wAcc = smoothstep(0.56, 0.94, f * 0.55 + r.y * 0.55) * shadowCut;
                    return float3(wMid, wPri, wAcc);
                } else if (styleId < 1.5) {
                    // 1: Silk Aurora Veil — sweeping translucent light ribbons
                    float2 sp = p * float2(1.1, 1.35);
                    float w1 = sin(sp.x * 2.1 + sp.y * 0.9 + t * 0.85 + fbm3(sp + t * 0.3) * 2.4);
                    float w2 = sin(sp.x * 1.6 - sp.y * 1.4 - t * 0.68 + fbm3(sp * 1.3 - t * 0.25) * 2.2);
                    float ribbon1 = exp(-abs(w1) * 1.85);
                    float ribbon2 = exp(-abs(w2) * 2.15);
                    float veil = fbm3(sp * 0.9 + float2(t * 0.35, -t * 0.2));
                    float wMid = clamp(veil * 0.85 + ribbon2 * 0.35, 0.0, 1.0);
                    float wPri = clamp(ribbon1 * 0.78 + ribbon2 * 0.42, 0.0, 1.0);
                    float wAcc = clamp(ribbon1 * ribbon2 * 1.35 + pow(max(ribbon1, 0.001), 2.6) * 0.55, 0.0, 1.0);
                    return float3(wMid, wPri, wAcc);
                } else if (styleId < 2.5) {
                    // 2: Smoked Glass & Bokeh — dreamy out-of-focus luminous orbs
                    float2 c1 = float2(sin(t * 0.62) * 0.42, cos(t * 0.48 * 1.414) * 0.52);
                    float2 c2 = float2(cos(t * 0.51 * 1.618) * 0.48, sin(t * 0.57) * 0.45);
                    float2 c3 = float2(sin(t * 0.43 * 1.618 + 2.1) * 0.38, -cos(t * 0.64 + 1.0) * 0.46);
                    float2 c4 = float2(-cos(t * 0.39 + 0.6) * 0.50, sin(t * 0.41 * 1.414 + 2.4) * 0.35);
                    float b1 = exp(-dot(p - c1, p - c1) * 2.35);
                    float b2 = exp(-dot(p - c2, p - c2) * 2.85);
                    float b3 = exp(-dot(p - c3, p - c3) * 3.60);
                    float b4 = exp(-dot(p - c4, p - c4) * 2.10);
                    float frost = fbm3(p * 1.6 + t * 0.18) * 0.18;
                    float wMid = clamp(b4 * 0.95 + b1 * 0.45 + frost, 0.0, 1.0);
                    float wPri = clamp(b1 * 0.85 + b2 * 0.75, 0.0, 1.0);
                    float wAcc = clamp(b3 * 0.95 + b1 * b2 * 0.65, 0.0, 1.0);
                    return float3(wMid, wPri, wAcc);
                } else if (styleId < 3.5) {
                    // 3: Fluid Onyx & Marble — delicate backlit mineral veins
                    float2 mp = p * 1.45;
                    float n1 = fbm3(mp + float2(t * 0.32, -t * 0.22));
                    float n2 = fbm3(mp * 1.4 + float2(n1 * 2.2, -n1 * 1.8) + float2(-t * 0.26, t * 0.20));
                    float vein = abs(sin((mp.x * 1.8 + mp.y * 1.3 + n2 * 3.8) * 1.65));
                    float silkVein = 1.0 - smoothstep(0.0, 0.62, vein);
                    float fineGlow = 1.0 - smoothstep(0.0, 0.24, vein);
                    float wMid = smoothstep(0.18, 0.80, n1);
                    float wPri = clamp(silkVein * 0.82 + n2 * 0.32, 0.0, 1.0);
                    float wAcc = clamp(fineGlow * 0.92 + silkVein * n2 * 0.35, 0.0, 1.0);
                    return float3(wMid, wPri, wAcc);
                } else {
                    // 4: Ambient Monolith — serene breathing vertical luminous column
                    float sway = sin(p.y * 1.4 + t * 0.65) * 0.16 + (fbm3(p * 1.2 + t * 0.22) - 0.5) * 0.35;
                    float colDist = abs(p.x - sway);
                    float breath = 0.88 + 0.14 * sin(t * 0.95);
                    float aura = exp(-colDist * colDist * (3.2 / breath));
                    float core = exp(-colDist * colDist * (11.0 / breath)) * exp(-p.y * p.y * 1.1);
                    float cloud = fbm3(p * 1.35 + float2(0.0, -t * 0.32));
                    float wMid = clamp(aura * 0.75 + cloud * 0.30, 0.0, 1.0);
                    float wPri = clamp(aura * (0.65 + 0.45 * cloud), 0.0, 1.0);
                    float wAcc = clamp(core * 0.95 + aura * cloud * 0.28, 0.0, 1.0);
                    return float3(wMid, wPri, wAcc);
                }
            }

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / max(uRes, float2(1.0, 1.0));
                float aspect = uRes.x / max(uRes.y, 1.0);

                // Center-normalized coordinates with gentle Lock->Home bloom expansion
                float bloomScale = 1.0 + uLockBlend * 0.08 + uZoom * 0.04;
                float2 p = (uv - 0.5) * float2(aspect * 2.0, 2.0) * bloomScale;
                p.y -= uLockBlend * 0.09; // Slightly calmer upper space for lock clock
                p += uOffset;

                float3 wA = evalStyle(uStyleA, p, uTime);
                float3 w = wA;
                if (uStyleMix > 0.001) {
                    float3 wB = evalStyle(uStyleB, p, uTime);
                    w = mix(wA, wB, uStyleMix);
                }

                // Compose rich 4-color depth in linear light space
                float3 col = mix(uCol0, uCol1, clamp(w.x, 0.0, 1.0));
                col = mix(col, uCol2, clamp(w.y * 0.92, 0.0, 1.0));
                col += uCol3 * (clamp(w.z, 0.0, 1.0) * 0.52);

                // Charging luminous warmth wave rising gently from bottom edge
                if (uChargeRipple >= 0.0 && uChargeRipple <= 1.0) {
                    float waveY = 1.05 - uChargeRipple * 1.25;
                    float distY = abs(uv.y - waveY);
                    float band = exp(-distY * distY * 36.0) * sin(uChargeRipple * 3.1415926);
                    col += (uCol3 * 0.45 + float3(0.18, 0.26, 0.24)) * band;
                }

                // OLED icon & status-bar legibility cushion (subtle top/bottom edge velvet vignette)
                float topGuard = smoothstep(0.0, 0.20, uv.y);
                float botGuard = smoothstep(1.0, 0.80, uv.y);
                float edgeVelvet = mix(0.76, 1.0, topGuard * botGuard);
                // Slightly deeper top on Lock Screen for crisp clock contrast
                float lockTop = mix(1.0, mix(0.74, 1.0, smoothstep(0.0, 0.36, uv.y)), uLockBlend);
                col *= edgeVelvet * lockTop;

                // Night OLED comfort & One UI app/shade zoom comfort
                col *= (1.0 - uNightDim * 0.24) * (1.0 - uZoom * 0.08);

                // Filmic soft highlight rolloff so vibrant colors never clip harshly
                col = col / (1.0 + col * 0.28);

                // Convert linear -> sRGB
                float3 srgb = pow(max(col, float3(0.0)), float3(1.0 / 2.2));

                // Fine per-pixel triangular film-grain dither (eliminates 100% of OLED banding)
                float nA = hash21(fragCoord + fract(uTime * 0.13));
                float nB = hash21(fragCoord * 1.13 + float2(31.7, 17.3) - fract(uTime * 0.11));
                float triDither = (nA + nB - 1.0) * (1.35 / 255.0);
                srgb = clamp(srgb + triDither, 0.0, 1.0);

                return half4(srgb * uAlpha, uAlpha);
            }
        """
    }
}
