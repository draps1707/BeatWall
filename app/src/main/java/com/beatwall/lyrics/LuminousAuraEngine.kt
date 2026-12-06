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
import kotlin.math.exp
import kotlin.math.sin

/**
 * BeatWall v17.0 — Luminous Aura Reimagined (4-Style Sculpted OLED Living Gallery)
 *
 * Replaces soft mid-tone blobs with 4 distinct, razor-sharp sculpted OLED light forms
 * over true #000000 pitch-black velvet — auto-morphing smoothly across the day, shifting
 * fresh on unlock, and staying ice-cold (~24 fps idle, 0 fps One UI yield, zero gyro):
 *   0. Liquid Prism Silk   — 3D folding iridescent glass ribbons with specular highlights
 *   1. Arctic Aurora       — tall shimmering vertical light curtains over OLED night
 *   2. Molten Caustics     — razor-crisp glowing liquid-light filament webs
 *   3. Prismatic Halos     — floating luminous glass rings with chromatic dispersion rims
 */
class LuminousAuraEngine {

    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val motePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var runtimeShader: RuntimeShader? = null
    private var shaderInitAttempted = false

    private var fluidPhase = 0.0
    private var styleTimerSec = 0.0
    private var colorDriftSec = 0.0
    private var chargeRippleProgress = 0f
    private var chargeRippleActive = false

    // 4-Style auto-evolving Living Gallery state
    private var styleA = 0
    private var styleB = 1
    private var styleBlend = 0f
    private var morphingStyle = false

    // Song-Soul memory when transitioning back from Music
    private var songSoulPalette: AuraPalette? = null
    private var songSoulWeight = 0f
    private var songSoulDecayActive = false

    // Curated HDR-vibrant 4-color neon/jewel palettes designed specifically for pitch-black OLED
    private val jewelPalettes = arrayOf(
        intArrayOf(0xFF00F0FF.toInt(), 0xFFFF2E93.toInt(), 0xFF7B2FFF.toInt(), 0xFFFFD166.toInt()), // Cyber Prism
        intArrayOf(0xFF00FFA3.toInt(), 0xFF00D4FF.toInt(), 0xFF8B5CF6.toInt(), 0xFFFF5EBF.toInt()), // Arctic Aurora
        intArrayOf(0xFFFF6B35.toInt(), 0xFFFF2A85.toInt(), 0xFFFFC857.toInt(), 0xFF6C3BFF.toInt()), // Molten Sunset
        intArrayOf(0xFF38BDF8.toInt(), 0xFF6366F1.toInt(), 0xFFD946EF.toInt(), 0xFFFDE047.toInt()), // Royal Sapphire Prism
        intArrayOf(0xFF10B981.toInt(), 0xFF06B6D4.toInt(), 0xFFA855F7.toInt(), 0xFFF9A8D4.toInt()), // Emerald Nebula
        intArrayOf(0xFFFF4D6D.toInt(), 0xFFFF9E00.toInt(), 0xFF00E5FF.toInt(), 0xFFFFF3B0.toInt()), // Solar Flare
        intArrayOf(0xFF7C3AED.toInt(), 0xFFEC4899.toInt(), 0xFF22D3EE.toInt(), 0xFFFEF08A.toInt()), // Velvet Orchid
        intArrayOf(0xFF00E5FF.toInt(), 0xFF2979FF.toInt(), 0xFFE040FB.toInt(), 0xFFFFD740.toInt())  // Electric Indigo
    )
    private var paletteIdxA = 0
    private var paletteIdxB = 1
    private var paletteBlend = 0f

    // Current blended sRGB colors (used for WallpaperColors & shader)
    private var curCol0 = jewelPalettes[0][0]
    private var curCol1 = jewelPalettes[0][1]
    private var curCol2 = jewelPalettes[0][2]
    private var curCol3 = jewelPalettes[0][3]

    private var smoothPageOffset = 0f
    private var lastShuffleSeed = Int.MIN_VALUE

    // 48 crisp floating micro-light motes (zero per-frame allocations -> instant 8K sharpness!)
    private val moteCount = 48
    private val moteX = FloatArray(moteCount)
    private val moteY = FloatArray(moteCount)
    private val moteSize = FloatArray(moteCount)
    private val motePhase = FloatArray(moteCount)
    private val moteSpeed = FloatArray(moteCount)
    private val moteDepth = FloatArray(moteCount)

    init {
        var seed = 0xA04A8817L
        fun nextF(): Float {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return ((seed ushr 33).toInt() and 0x7FFFFFFF) / 2147483647.0f
        }
        for (i in 0 until moteCount) {
            moteX[i] = nextF()
            moteY[i] = nextF()
            moteSize[i] = 0.85f + nextF() * 1.65f
            motePhase[i] = nextF() * (2.0 * PI).toFloat()
            moteSpeed[i] = 0.004f + nextF() * 0.010f
            moteDepth[i] = 0.45f + nextF() * 0.85f
        }
    }

    fun currentPrimaryColor(): Int = curCol0
    fun currentSecondaryColor(): Int = curCol2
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
        // Greet each unlock (after >90s sleep) with a fresh sculpted light style & jewel palette!
        advanceStyleAndPalette()
    }

    private fun advanceStyleAndPalette() {
        if (!morphingStyle) {
            styleB = (styleA + 1) % 4
            morphingStyle = true
            styleBlend = 0f
            styleTimerSec = 0.0
        }
        paletteIdxA = paletteIdxB
        paletteIdxB = (paletteIdxB + 1) % jewelPalettes.size
        paletteBlend = 0f
        colorDriftSec = 0.0
    }

    fun isActivelyAnimatingExtra(): Boolean {
        return chargeRippleActive || morphingStyle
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

        // Smooth continuous living motion
        fluidPhase = (fluidPhase + dt.toDouble() * 0.65) % 100000.0
        styleTimerSec += dt.toDouble()
        colorDriftSec += dt.toDouble()

        val pageBlend = 1f - exp(-dt * 9.5f)
        smoothPageOffset += (targetPageOffset - smoothPageOffset) * pageBlend

        if (chargeRippleActive) {
            chargeRippleProgress += dt / 2.2f
            if (chargeRippleProgress >= 1f) {
                chargeRippleActive = false
                chargeRippleProgress = 0f
            }
        }

        // Quick Settings tile tap -> morph immediately into next sculpted style + fresh jewel palette!
        if (lastShuffleSeed != config.paletteShuffleSeed) {
            if (lastShuffleSeed != Int.MIN_VALUE) {
                advanceStyleAndPalette()
            }
            lastShuffleSeed = config.paletteShuffleSeed
        }

        // Auto-morph across all 4 sculpted OLED light styles every 90 seconds (10s silky morph)
        if (!morphingStyle && styleTimerSec >= 90.0) {
            styleB = (styleA + 1) % 4
            morphingStyle = true
            styleBlend = 0f
            styleTimerSec = 0.0
        }
        if (morphingStyle) {
            styleBlend += dt / 10.0f
            if (styleBlend >= 1f) {
                styleA = styleB
                styleB = (styleA + 1) % 4
                styleBlend = 0f
                morphingStyle = false
            }
        }

        // Continuous vibrant jewel palette drift (smoothly cycles every 38s)
        val cycleSec = 38.0
        if (colorDriftSec >= cycleSec) {
            colorDriftSec -= cycleSec
            paletteIdxA = paletteIdxB
            paletteIdxB = (paletteIdxB + 1) % jewelPalettes.size
        }
        val pRaw = (colorDriftSec / cycleSec).toFloat().coerceIn(0f, 1f)
        paletteBlend = pRaw * pRaw * (3f - 2f * pRaw)

        val pA = jewelPalettes[paletteIdxA]
        val pB = jewelPalettes[paletteIdxB]
        var c0 = lerpColor(pA[0], pB[0], paletteBlend)
        var c1 = lerpColor(pA[1], pB[1], paletteBlend)
        var c2 = lerpColor(pA[2], pB[2], paletteBlend)
        var c3 = lerpColor(pA[3], pB[3], paletteBlend)

        // Song-Soul subtle color inheritance when transitioning back from music
        val soul = songSoulPalette
        if (soul != null && songSoulWeight > 0.002f && config.inheritSongPalette) {
            if (songSoulDecayActive) {
                songSoulWeight = (songSoulWeight - dt / 24f).coerceAtLeast(0f)
                if (songSoulWeight <= 0.002f) {
                    songSoulPalette = null
                    songSoulDecayActive = false
                }
            }
            val w = (songSoulWeight * 0.65f).coerceIn(0f, 0.65f)
            c0 = lerpColor(c0, soul.accent, w)
            c1 = lerpColor(c1, soul.mid, w)
            c2 = lerpColor(c2, soul.bright, w)
            c3 = lerpColor(c3, soul.highlight, w)
        }

        curCol0 = c0
        curCol1 = c1
        curCol2 = c2
        curCol3 = c3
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val shader = getOrCreateShader()
            if (shader != null) {
                val t = fluidPhase.toFloat()
                val easedBlend = styleBlend * styleBlend * (3f - 2f * styleBlend)

                shader.setFloatUniform("uRes", width.toFloat(), height.toFloat())
                shader.setFloatUniform("uTime", t)
                shader.setFloatUniform("uStyleA", styleA.toFloat())
                shader.setFloatUniform("uStyleB", styleB.toFloat())
                shader.setFloatUniform("uStyleBlend", easedBlend)
                shader.setFloatUniform("uLockBlend", lockBlend.coerceIn(0f, 1f))
                shader.setFloatUniform("uNightDim", nightDim)
                shader.setFloatUniform("uChargeRipple", if (chargeRippleActive) chargeRippleProgress else -1f)
                shader.setFloatUniform("uOffset", smoothPageOffset * 0.24f, 0f)
                shader.setFloatUniform("uCol0", rF(curCol0), gF(curCol0), bF(curCol0))
                shader.setFloatUniform("uCol1", rF(curCol1), gF(curCol1), bF(curCol1))
                shader.setFloatUniform("uCol2", rF(curCol2), gF(curCol2), bF(curCol2))
                shader.setFloatUniform("uCol3", rF(curCol3), gF(curCol3), bF(curCol3))
                shader.setFloatUniform("uAlpha", alphaF)

                shaderPaint.shader = shader
                shaderPaint.alpha = 255
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shaderPaint)

                // Razor-sharp floating micro-light motes (gives instant 8K perceived sharpness!)
                drawLuminousMotes(canvas, width, height, lockBlend, alphaF * (1f - nightDim * 0.10f))
                return
            }
        }

        // Crisp OLED fallback for Android 12 (API 31-32)
        drawFallbackCanvas(canvas, width, height, masterAlpha)
    }

    private fun drawLuminousMotes(
        canvas: Canvas,
        width: Int,
        height: Int,
        lockBlend: Float,
        alphaScale: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val t = fluidPhase.toFloat()
        val shiftY = -lockBlend.coerceIn(0f, 1f) * h * 0.035f
        for (i in 0 until moteCount) {
            val px = ((moteX[i] * w + smoothPageOffset * w * 0.08f * moteDepth[i] + sin(t * 0.25f + motePhase[i]) * w * 0.015f) % w + w) % w
            val py = (((moteY[i] - t * moteSpeed[i]) % 1f + 1f) % 1f) * h + shiftY * moteDepth[i]
            if (py < -4f || py > h + 4f) continue
            val tw = 0.25f + 0.75f * (0.5f + 0.5f * sin(t * 1.8f + motePhase[i]))
            val a = (tw * alphaScale * 175f).toInt().coerceIn(0, 255)
            if (a <= 5) continue
            val baseCol = when (i % 4) {
                0 -> 0xFFFFFFFF.toInt()
                1 -> curCol0
                2 -> curCol3
                else -> curCol1
            }
            motePaint.color = (baseCol and 0x00FFFFFF) or (a shl 24)
            canvas.drawCircle(px, py, moteSize[i], motePaint)
        }
    }

    private fun drawFallbackCanvas(canvas: Canvas, width: Int, height: Int, masterAlpha: Int) {
        canvas.drawColor(Color.argb(masterAlpha, 2, 3, 8))
        val cx = width * 0.5f
        val cy = height * 0.48f
        val rad = maxOf(width, height) * 0.55f
        fallbackPaint.shader = RadialGradient(
            cx, cy, rad,
            intArrayOf(curCol0, curCol1, 0x00000000),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        fallbackPaint.alpha = (masterAlpha * 0.85f).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackPaint)
        fallbackPaint.shader = null
    }

    fun currentWallpaperColors(): WallpaperColors {
        return WallpaperColors(
            Color.valueOf(curCol3),
            Color.valueOf(curCol0),
            Color.valueOf(curCol2),
            WallpaperColors.HINT_SUPPORTS_DARK_THEME
        )
    }

    private fun getOrCreateShader(): RuntimeShader? {
        if (shaderInitAttempted) return runtimeShader
        shaderInitAttempted = true
        return try {
            RuntimeShader(AGSL_SCULPTED_LIGHT_GALLERY).also { runtimeShader = it }
        } catch (_: Throwable) {
            null
        }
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

    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt()
        )
    }

    private fun rF(c: Int): Float = Color.red(c) / 255f
    private fun gF(c: Int): Float = Color.green(c) / 255f
    private fun bF(c: Int): Float = Color.blue(c) / 255f

    companion object {
        // Ultra-lean, SkSL-safe 4-Style Sculpted OLED Light Gallery (14 uniforms, zero 'f' suffixes, zero uZoom)
        private const val AGSL_SCULPTED_LIGHT_GALLERY = """
            uniform float2 uRes;
            uniform float uTime;
            uniform float uStyleA;
            uniform float uStyleB;
            uniform float uStyleBlend;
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
                float2 q = fract(p * float2(123.34, 456.21));
                q += dot(q, q + 45.32);
                return fract(q.x * q.y);
            }

            // Style 0: Liquid Prism Silk (3D folded iridescent glass ribbons over pitch-black OLED)
            float3 evalPrismSilk(float2 p, float t) {
                float3 col = float3(0.008, 0.010, 0.022);
                float x = p.x;
                float y = p.y;

                // Ribbon 1 — sweeping cyan/violet glass fold with razor specular edge
                float c1 = sin(x * 1.9 + t * 0.42) * 0.34 + cos(x * 0.9 - t * 0.28) * 0.16 - 0.18;
                float d1 = abs(y - c1);
                float body1 = exp(-d1 * 4.2);
                float spec1 = exp(-d1 * 28.0);
                float prism1 = exp(-abs(y - c1 - 0.035) * 14.0);
                col += uCol0 * (body1 * 0.72) + uCol2 * (prism1 * 0.55) + (uCol3 * 0.5 + float3(0.5, 0.5, 0.5)) * (spec1 * 0.65);

                // Ribbon 2 — opposing magenta/amber silk wave
                float c2 = cos(x * 1.7 - t * 0.36 + 1.2) * 0.38 + sin(x * 1.1 + t * 0.24) * 0.14 + 0.16;
                float d2 = abs(y - c2);
                float body2 = exp(-d2 * 3.8);
                float spec2 = exp(-d2 * 24.0);
                float prism2 = exp(-abs(y - c2 + 0.04) * 12.0);
                col += uCol1 * (body2 * 0.78) + uCol3 * (prism2 * 0.52) + float3(0.95, 0.92, 1.0) * (spec2 * 0.55);

                // Ribbon 3 — deep vertical diagonal sheen
                float c3 = sin((x + y * 0.45) * 2.2 + t * 0.30) * 0.30;
                float d3 = abs(y * 0.75 - x * 0.35 - c3);
                col += mix(uCol2, uCol0, 0.5) * exp(-d3 * 5.2) * 0.42;

                return col;
            }

            // Style 1: Arctic Aurora Curtains (shimmering vertical northern lights over OLED night)
            float3 evalAurora(float2 p, float t) {
                float3 col = float3(0.006, 0.009, 0.020);
                float x = p.x;
                float y = p.y;

                // Curtain 1
                float wave1 = sin(x * 2.1 + t * 0.35) * 0.26 + cos(x * 3.4 - t * 0.22) * 0.09 - 0.12;
                float dy1 = y - wave1;
                float base1 = smoothstep(-0.08, 0.03, dy1) * exp(-max(dy1, 0.0) * 2.4);
                float rays1 = 0.62 + 0.38 * sin(x * 14.0 + sin(y * 2.5 + t * 0.4) * 2.2 + t * 0.75);
                float edge1 = exp(-abs(dy1) * 22.0);
                col += mix(uCol0, uCol2, clamp(dy1 * 1.6, 0.0, 1.0)) * (base1 * rays1 * 0.95);
                col += (uCol3 * 0.55 + float3(0.45, 0.50, 0.50)) * (edge1 * rays1 * 0.55);

                // Curtain 2 (higher violet/rose veil)
                float wave2 = cos(x * 1.8 - t * 0.28 + 2.0) * 0.28 + sin(x * 2.9 + t * 0.19) * 0.08 + 0.22;
                float dy2 = y - wave2;
                float base2 = smoothstep(-0.09, 0.04, dy2) * exp(-max(dy2, 0.0) * 2.1);
                float rays2 = 0.60 + 0.40 * cos(x * 11.5 - t * 0.55 + y * 1.8);
                float edge2 = exp(-abs(dy2) * 18.0);
                col += mix(uCol1, uCol3, clamp(dy2 * 1.4, 0.0, 1.0)) * (base2 * rays2 * 0.88);
                col += uCol1 * (edge2 * 0.45);

                return col;
            }

            // Style 2: Molten Light Caustics (sharp glowing liquid-light filament web)
            float3 evalCaustics(float2 p, float t) {
                float3 col = float3(0.007, 0.008, 0.018);
                float2 q = p * 2.15;
                float2 w1 = q + float2(sin(q.y * 1.4 + t * 0.38) * 0.65, cos(q.x * 1.3 - t * 0.32) * 0.65);
                float2 w2 = w1 + float2(cos(w1.y * 1.6 - t * 0.29) * 0.45, sin(w1.x * 1.5 + t * 0.34) * 0.45);

                float f1 = abs(sin(w1.x * 1.25 + t * 0.20) + cos(w1.y * 1.25 - t * 0.18));
                float f2 = abs(sin(w2.x * 1.45 - t * 0.24) + cos(w2.y * 1.45 + t * 0.21));

                float web1 = exp(-f1 * 4.5);
                float core1 = exp(-f1 * 18.0);
                float web2 = exp(-f2 * 4.8);
                float core2 = exp(-f2 * 16.0);

                col += uCol0 * (web1 * 0.72) + uCol1 * (web2 * 0.75);
                col += uCol2 * (web1 * web2 * 0.90);
                col += (uCol3 * 0.65 + float3(0.35, 0.35, 0.35)) * ((core1 + core2) * 0.48);

                // Subtle radial focus so center sparkles while outer edges stay deep velvet
                float radFade = exp(-dot(p, p) * 0.42);
                return col * (0.45 + 0.75 * radFade);
            }

            // Style 3: Prismatic Glass Halos (3D floating luminous rings with chromatic rims)
            float3 evalHalos(float2 p, float t) {
                float3 col = float3(0.006, 0.008, 0.018);

                float2 c0 = float2(sin(t * 0.27) * 0.22, cos(t * 0.23) * 0.24 - 0.12);
                float r0 = 0.46 + 0.04 * sin(t * 0.40);
                float d0 = abs(length((p - c0) * float2(1.0, 0.86)) - r0);
                col += uCol0 * exp(-d0 * 11.0) * 0.85 + uCol2 * exp(-abs(d0 - 0.025) * 18.0) * 0.55;
                col += float3(0.95, 0.96, 1.0) * exp(-d0 * 38.0) * 0.62;

                float2 c1 = float2(cos(t * 0.21 + 2.1) * 0.26, sin(t * 0.25 + 1.4) * 0.26 + 0.16);
                float r1 = 0.38 + 0.04 * cos(t * 0.35);
                float d1 = abs(length((p - c1) * float2(0.88, 1.0)) - r1);
                col += uCol1 * exp(-d1 * 10.5) * 0.88 + uCol3 * exp(-abs(d1 - 0.028) * 16.0) * 0.58;
                col += (uCol3 * 0.5 + float3(0.5, 0.5, 0.5)) * exp(-d1 * 34.0) * 0.55;

                // Soft central glowing jewel core
                float core = exp(-dot(p - c0 * 0.5, p - c0 * 0.5) * 3.8);
                col += mix(uCol2, uCol0, 0.5) * (core * 0.34);

                return col;
            }

            float3 evalStyle(float id, float2 p, float t) {
                if (id < 0.5) return evalPrismSilk(p, t);
                if (id < 1.5) return evalAurora(p, t);
                if (id < 2.5) return evalCaustics(p, t);
                return evalHalos(p, t);
            }

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / max(uRes, float2(1.0, 1.0));
                float aspect = uRes.x / max(uRes.y, 1.0);
                float bloomScale = 1.0 + uLockBlend * 0.055;
                float2 p = (uv - 0.5) * float2(aspect * 2.0, 2.0) * bloomScale + uOffset;
                p.y -= uLockBlend * 0.045;

                float3 col = evalStyle(uStyleA, p, uTime);
                if (uStyleBlend > 0.002) {
                    float3 colB = evalStyle(uStyleB, p, uTime);
                    col = mix(col, colB, uStyleBlend);
                }

                // Charging harmonic light wave
                if (uChargeRipple >= 0.0 && uChargeRipple <= 1.0) {
                    float distY = abs(uv.y - (1.05 - uChargeRipple * 1.25));
                    float band = exp(-distY * distY * 36.0) * sin(uChargeRipple * 3.1415926);
                    col += (uCol3 * 0.65 + float3(0.30, 0.35, 0.40)) * band;
                }

                // HDR jewel vibrancy + smooth filmic highlight rolloff (preserves deep OLED blacks!)
                float luma = dot(col, float3(0.2126, 0.7152, 0.0722));
                col = max(mix(float3(luma, luma, luma), col, 1.28), float3(0.0, 0.0, 0.0));
                col *= (1.0 - uNightDim * 0.14);
                col = col / (1.0 + col * 0.35);

                // Anti-banding micro-dither
                float dither = (hash21(fragCoord + fract(uTime * 0.17)) - 0.5) * (1.5 / 255.0);
                col = clamp(col + dither, 0.0, 1.0);

                return half4(col * uAlpha, uAlpha);
            }
        """
    }
}
