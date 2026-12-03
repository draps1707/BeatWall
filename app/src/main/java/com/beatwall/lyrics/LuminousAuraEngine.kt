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
 * Resolution-independent 8K GPU Fluid Engine (AGSL RuntimeShader on API 33+,
 * with zero-allocation Canvas fallback on API 31-32 or software canvases).
 *
 * Directly inspired by BeatWall's ArtEffectProcessor + ProceduralAnimator music aesthetic:
 * - True high-contrast OLED depth: sculpted dark velvet shadows (~35% of frame) framing
 *   two spatially-separated, blazing jewel color masses + a localized luminous highlight.
 * - Built-in 1.38x OLED vibrance boost so colors glow with breathtaking richness, never
 *   washing out into flat pastel.
 * - ZERO zoom-dimming or zoom-rescaling (App Drawer & Notification Shade never jump brightness).
 * - Smoothly auto-morphs across 5 distinct luxury fluid compositions + infinite OKLCH
 *   & curated jewel palettes + seamless Song-Soul continuity + zero OLED banding.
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

    // Start on Saffron & Charcoal (rich, dramatic jewel glow immediately on Frame 1)
    private var curCol0 = 0xFF0E0503.toInt()
    private var curCol1 = 0xFF7A1C06.toInt()
    private var curCol2 = 0xFFFF5500.toInt()
    private var curCol3 = 0xFFFFB057.toInt()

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
        colorDriftSec += 24.0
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

        // Ease fluid speed gently when fully covered; never alter brightness or scale on zoom
        val zoomEase = (1f - zoomAmount.coerceIn(0f, 1f) * 0.75f).coerceIn(0.20f, 1f)
        fluidPhase = (fluidPhase + dt.toDouble() * 0.24 * zoomEase) % 100000.0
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

        // Gradually drift away from paused music colors over ~10 minutes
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
        // Alternate hand-crafted multi-hue masterpieces with infinite OKLCH harmonies
        return if ((stepIdx and 1) == 0) {
            AuraPaletteEngine.curatedAt(stepIdx / 2)
        } else {
            AuraPaletteEngine.generateHarmonicPalette(stepIdx)
        }
    }

    private fun updateTargetColors(config: AuraConfig) {
        val flowPos = colorDriftSec / 45.0 + config.paletteShuffleSeed
        val idxA = kotlin.math.floor(flowPos).toInt()
        val frac = smoothstep((flowPos - idxA).toFloat())
        val pA = paletteForAutoStep(idxA)
        val pB = paletteForAutoStep(idxA + 1)

        val base0 = AuraPaletteEngine.lerpOklab(pA.darkBase, pB.darkBase, frac, labScratchA, labScratchB)
        val base1 = AuraPaletteEngine.lerpOklab(pA.secondaryJewel, pB.secondaryJewel, frac, labScratchA, labScratchB)
        val base2 = AuraPaletteEngine.lerpOklab(pA.primaryJewel, pB.primaryJewel, frac, labScratchA, labScratchB)
        val base3 = AuraPaletteEngine.lerpOklab(pA.accentHighlight, pB.accentHighlight, frac, labScratchA, labScratchB)

        val soul = songSoulPalette
        val sW = if (soul != null) smoothstep(songSoulWeight) else 0f
        val target0 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(base0, soul.darkBase, sW, labScratchA, labScratchB) else base0
        val target1 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(base1, soul.secondaryJewel, sW, labScratchA, labScratchB) else base1
        val target2 = if (soul != null && sW > 0.005f) AuraPaletteEngine.lerpOklab(base2, soul.primaryJewel, sW, labScratchA, labScratchB) else base2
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

        val nightDim = computeNightComfortFactor()

        // Smoothly morphs across all 5 high-contrast fluid compositions (~75s each, 14s cross-morph)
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
        nightDim: Float,
        masterAlpha: Int
    ) {
        val alphaF = (masterAlpha / 255f).coerceIn(0f, 1f) * (1f - nightDim * 0.08f)
        fallbackPaint.shader = null
        fallbackPaint.color = curCol0
        fallbackPaint.alpha = masterAlpha
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fallbackPaint)

        val t = fluidPhase + unlockNudgeOffset
        val pxOff = (smoothPageOffset * 0.12f + smoothTiltX * 0.05f) * w
        val pyOff = (smoothTiltY * 0.04f + lockBlend * 0.03f) * h

        val cx1 = w * (0.28f + 0.24f * sin(t * 0.65).toFloat()) + pxOff
        val cy1 = h * (0.30f + 0.16f * cos(t * 0.52 * 1.414).toFloat()) + pyOff
        val cx2 = w * (0.74f - 0.24f * cos(t * 0.58 * 1.618).toFloat()) + pxOff * 1.3f
        val cy2 = h * (0.68f + 0.14f * sin(t * 0.48).toFloat()) + pyOff
        val cx3 = w * (0.48f + 0.20f * sin(t * 0.44 * 1.618 + 1.2).toFloat()) + pxOff * 1.6f
        val cy3 = h * (0.44f - 0.16f * cos(t * 0.54 + 0.7).toFloat()) + pyOff

        drawFallbackPool(canvas, 0, cx1, cy1, w * 0.72f, h * 0.42f, withAlpha(curCol2, (235 * alphaF).toInt()))
        drawFallbackPool(canvas, 1, cx2, cy2, w * 0.68f, h * 0.40f, withAlpha(curCol1, (220 * alphaF).toInt()))
        drawFallbackPool(canvas, 2, cx3, cy3, w * 0.46f, h * 0.28f, withAlpha(curCol3, (175 * alphaF).toInt()))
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
                RadialGradient(0f, 0f, 1f, intArrayOf(qCol, midCol, Color.TRANSPARENT), floatArrayOf(0f, 0.50f, 1f), Shader.TileMode.CLAMP)
                    .also { fbColA = qCol; fbShA = it }
            }
            1 -> if (fbColB == qCol && fbShB != null) fbShB!! else {
                RadialGradient(0f, 0f, 1f, intArrayOf(qCol, midCol, Color.TRANSPARENT), floatArrayOf(0f, 0.50f, 1f), Shader.TileMode.CLAMP)
                    .also { fbColB = qCol; fbShB = it }
            }
            else -> if (fbColC == qCol && fbShC != null) fbShC!! else {
                RadialGradient(0f, 0f, 1f, intArrayOf(qCol, midCol, Color.TRANSPARENT), floatArrayOf(0f, 0.50f, 1f), Shader.TileMode.CLAMP)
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
        // AGSL (SkSL) High-Contrast OLED Liquid Glass Shader (Android 13+ / API 33+)
        // Modeled on ArtEffectProcessor: spatially separated blazing jewel masses +
        // deep sculptural dark velvet shadows + 1.38x saturation punch + zero zoom-dimming.
        private const val AGSL_LUMINOUS_AURA = """
            uniform float2 uRes;
            uniform float uTime;
            uniform float uStyleA;
            uniform float uStyleB;
            uniform float uStyleMix;
            uniform float uLockBlend;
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

            // Smooth organic domain warp (recreates luxury 68px GPU-blurred oil-glass curves)
            float2 fluidWarp(float2 p, float t) {
                float2 w1 = float2(
                    sin(p.y * 1.65 + t * 0.48) * 0.28 + cos(p.x * 1.25 - t * 0.36) * 0.18,
                    cos(p.x * 1.55 + t * 0.42) * 0.28 + sin(p.y * 1.35 - t * 0.32) * 0.18
                );
                float2 q = p + w1 * 0.60;
                float2 w2 = float2(
                    sin(q.y * 2.10 - t * 0.31 + 1.4) * 0.14,
                    cos(q.x * 1.95 + t * 0.27 + 2.2) * 0.14
                );
                return p + w1 + w2;
            }

            // Evaluates each of 5 spatially-separated, high-contrast OLED compositions
            float3 evalStyleColor(float styleId, float2 p, float t) {
                if (styleId < 0.5) {
                    // 0: Velvet Eclipse (ArtEffectProcessor signature: bold opposing jewel masses + sculptural dark valley)
                    float2 wp = fluidWarp(p, t);
                    // Opposing diagonal focal anchors so primary & secondary NEVER wash into one flat color
                    float2 cPri = float2(-0.34 + sin(t * 0.38) * 0.24, -0.36 + cos(t * 0.31 * 1.414) * 0.26);
                    float2 cSec = float2( 0.36 + cos(t * 0.34 * 1.618) * 0.24,  0.38 + sin(t * 0.36) * 0.26);
                    float2 cAcc = float2( 0.28 + sin(t * 0.42 + 1.5) * 0.28, -0.18 + cos(t * 0.33 + 0.9) * 0.34);
                    float2 cShd = float2(-0.18 + cos(t * 0.27 + 2.1) * 0.32,  0.22 + sin(t * 0.29 * 1.414) * 0.30);

                    float gPri = exp(-dot(wp - cPri, wp - cPri) * 2.15);
                    float gSec = exp(-dot(wp - cSec, wp - cSec) * 2.05);
                    float gAcc = exp(-dot(wp - cAcc, wp - cAcc) * 3.40);
                    float gShd = exp(-dot(wp - cShd, wp - cShd) * 2.30);

                    float3 col = uCol0;
                    col = mix(col, uCol1, clamp(gSec * 0.95, 0.0, 1.0));
                    col = mix(col, uCol2, clamp(gPri * 0.96, 0.0, 1.0));
                    // Sculptural dark silhouette pocket cutting dramatically through the light
                    col = mix(col, uCol0 * 0.55, clamp(gShd * 0.78, 0.0, 0.80));
                    // Localized backlit jewel hotspot
                    col += uCol3 * clamp(gAcc * 0.62 + gPri * gSec * 0.35, 0.0, 0.85);
                    return col;
                } else if (styleId < 1.5) {
                    // 1: Silk Aurora Curtains — blazing backlit ribbons separated by deep velvet night
                    float2 wp = fluidWarp(p * 0.92, t * 0.88);
                    float s1 = sin(wp.x * 2.15 + wp.y * 0.85 + t * 0.52);
                    float s2 = cos(wp.x * 1.55 - wp.y * 1.25 - t * 0.44);
                    float rib1 = exp(-(s1 * s1) * 3.4);
                    float rib2 = exp(-(s2 * s2) * 3.8);
                    float darkMask = smoothstep(-0.25, 0.65, sin(wp.y * 1.3 - wp.x * 0.7 + t * 0.25));

                    float3 col = uCol0;
                    col = mix(col, uCol1, clamp(rib2 * 0.92, 0.0, 1.0));
                    col = mix(col, uCol2, clamp(rib1 * 0.95 * (0.35 + 0.65 * darkMask), 0.0, 1.0));
                    col += uCol3 * clamp(rib1 * rib2 * 0.95 + rib1 * rib1 * 0.28, 0.0, 0.88);
                    return col;
                } else if (styleId < 2.5) {
                    // 2: Smoked Glass Bokeh — 3 crisp jewel orbs floating in deep obsidian space
                    float2 wp = p + float2(sin(p.y * 1.2 + t * 0.32), cos(p.x * 1.2 - t * 0.28)) * 0.14;
                    float2 b1 = float2(-0.30 + sin(t * 0.44) * 0.34, -0.28 + cos(t * 0.36 * 1.414) * 0.38);
                    float2 b2 = float2( 0.32 + cos(t * 0.38 * 1.618) * 0.34,  0.30 + sin(t * 0.41) * 0.36);
                    float2 b3 = float2(sin(t * 0.33 * 1.618 + 2.0) * 0.38, -cos(t * 0.45 + 1.1) * 0.42);

                    float o1 = exp(-dot(wp - b1, wp - b1) * 2.65);
                    float o2 = exp(-dot(wp - b2, wp - b2) * 2.50);
                    float o3 = exp(-dot(wp - b3, wp - b3) * 4.10);

                    float3 col = uCol0;
                    col = mix(col, uCol1, clamp(o2 * 0.95, 0.0, 1.0));
                    col = mix(col, uCol2, clamp(o1 * 0.95, 0.0, 1.0));
                    col += uCol3 * clamp(o3 * 0.72 + o1 * o2 * 0.55, 0.0, 0.92);
                    return col;
                } else if (styleId < 3.5) {
                    // 3: Backlit Onyx Flow — deep dark obsidian bands parted by glowing molten jewel currents
                    float2 wp = fluidWarp(p * 0.95, t * 0.82);
                    float d1 = wp.x * 0.82 + wp.y * 0.58;
                    float d2 = wp.x * 0.52 - wp.y * 0.85;
                    float v1 = sin(d1 * 2.25 + t * 0.44);
                    float v2 = cos(d2 * 1.95 - t * 0.36);
                    float veinPri = exp(-(v1 * v1) * 4.2);
                    float veinSec = exp(-(v2 * v2) * 3.6);
                    float core = exp(-(v1 * v1) * 11.0);

                    float3 col = uCol0;
                    col = mix(col, uCol1, clamp(veinSec * 0.88, 0.0, 1.0));
                    col = mix(col, uCol2, clamp(veinPri * 0.94, 0.0, 1.0));
                    col += uCol3 * clamp(core * 0.65 + veinPri * veinSec * 0.45, 0.0, 0.90);
                    return col;
                } else {
                    // 4: Binary Orbital Nebula (directly inspired by ProceduralAnimator)
                    float2 wp = fluidWarp(p * 0.90, t * 0.78);
                    float ang1 = t * 0.42;
                    float ang2 = -t * 0.34 * 1.618;
                    float2 orb1 = float2(cos(ang1) * 0.42, sin(ang1) * 0.52);
                    float2 orb2 = float2(cos(ang2) * 0.44, sin(ang2) * 0.48);
                    float2 rimC = float2(sin(t * 0.31 + 1.2) * 0.34, cos(t * 0.37) * 0.36);

                    float g1 = exp(-dot(wp - orb1, wp - orb1) * 2.35);
                    float g2 = exp(-dot(wp - orb2, wp - orb2) * 2.45);
                    float g3 = exp(-dot(wp - rimC, wp - rimC) * 3.80);

                    float3 col = uCol0;
                    col = mix(col, uCol1, clamp(g2 * 0.94, 0.0, 1.0));
                    col = mix(col, uCol2, clamp(g1 * 0.95, 0.0, 1.0));
                    col += uCol3 * clamp(g3 * 0.58 + g1 * g2 * 0.55, 0.0, 0.90);
                    return col;
                }
            }

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / max(uRes, float2(1.0, 1.0));
                float aspect = uRes.x / max(uRes.y, 1.0);

                // Subtle Lock->Home choreography only; ZERO zoom-rescaling on App Drawer / Shade
                float bloomScale = 1.0 + uLockBlend * 0.05;
                float2 p = (uv - 0.5) * float2(aspect * 2.0, 2.0) * bloomScale;
                p.y -= uLockBlend * 0.06;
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

                // ArtEffectProcessor-inspired 1.38x OLED jewel vibrance boost (keeps shadows deep & hues electric!)
                float luma = dot(col, float3(0.2126, 0.7152, 0.0722));
                col = max(mix(float3(luma), col, 1.38), float3(0.0));

                // Whisper-light top/bottom edge framing (0% center dimming; ZERO zoom dimming!)
                float topGuard = smoothstep(0.0, 0.14, uv.y);
                float botGuard = smoothstep(1.0, 0.86, uv.y);
                float edgeFrame = mix(0.84, 1.0, topGuard * botGuard);
                col *= edgeFrame * (1.0 - uNightDim * 0.08);

                // Gentle highlight rolloff so peak highlights stay velvety & colorful
                col = col / (1.0 + col * 0.18);

                // Linear -> sRGB
                float3 srgb = pow(max(col, float3(0.0)), float3(1.0 / 2.2));

                // Fine per-pixel triangular film-grain dither (zero OLED banding)
                float nA = hash21(fragCoord + fract(uTime * 0.13));
                float nB = hash21(fragCoord * 1.13 + float2(31.7, 17.3) - fract(uTime * 0.11));
                float triDither = (nA + nB - 1.0) * (1.35 / 255.0);
                srgb = clamp(srgb + triDither, 0.0, 1.0);

                return half4(srgb * uAlpha, uAlpha);
            }
        """
    }
}
