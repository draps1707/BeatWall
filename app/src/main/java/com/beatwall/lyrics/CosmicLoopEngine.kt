package com.beatwall.lyrics

import android.app.WallpaperColors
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
import kotlin.math.sqrt

/**
 * BeatWall v12.7 — Ananta (Infinite Cosmic Loop Engine)
 *
 * A seamless, never-ending logarithmic zoom ("Yatha Pinde Tatha Brahmande") cycling
 * continuously inward through 6 luminous realms with zero seam and zero reset:
 *   0. Inner Spark / Luminous Iris (Bindu — "Here, Within Us")
 *   1. Earth & Living Atmosphere ("Our Home")
 *   2. Ringed Solar Worlds ("The Solar System")
 *   3. Spiral Milky Way Galaxy ("The Galaxy")
 *   4. Cosmic Web / Neural Universe ("God Around Us & Within Us")
 *   5. Quantum Atom & Sacred Orbitals ("The Microcosm" -> blooms back into Inner Spark)
 *
 * Engineered with v12.6 Cool & Silent discipline:
 *   - Lean SkSL-safe AGSL cosmic nebula backdrop (all trig precomputed on CPU)
 *   - Unit-space pre-allocated RadialGradients, Paths, and Paints (zero per-frame allocations)
 *   - Only 2-3 active realms rendered at any instant (exponential scale + smooth cubic fade)
 *   - Adaptive refresh rate hook (~32 fps calm cosmic drift, instant 120 Hz on gestures/unlock)
 */
class CosmicLoopEngine {

    companion object {
        private const val REALM_COUNT = 6
        private const val CYCLE_DURATION_SEC = 54.0f // 9s per realm — meditative, never dizzying
        private const val ZOOM_RATE = 2.05f          // exp(-1.35*2.05)=0.063 .. exp(0)=1.0 .. exp(1.35*2.05)=15.9
        private const val VISIBLE_HALF_SPAN = 1.35f
        private const val STAR_COUNT = 96

        // Lean, SkSL-safe AGSL cosmic nebula shader (13 uniforms, zero 'f' suffixes, zero uZoom)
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

    // Subtle organic nebula drift with 3D parallax
    float2 q = p + uOffset * 0.14;
    float w1 = sin(q.y * 2.6 + uTime * 0.35) * 0.08;
    float w2 = cos(q.x * 2.4 - uTime * 0.28) * 0.08;
    float2 wp = q + float2(w1, w2);

    float d0 = dot(wp - uN0, wp - uN0);
    float d1 = dot(wp - uN1, wp - uN1);
    float d2 = dot(wp - uN2, wp - uN2);

    float g0 = exp(-d0 * 2.6);
    float g1 = exp(-d1 * 2.2);
    float g2 = exp(-d2 * 2.8);

    // Deep pitch-black OLED void base with rich volumetric nebula clouds
    float3 voidCol = float3(0.008, 0.012, 0.028);
    float3 neb = uCol0 * (g0 * 0.42) + uCol1 * (g1 * 0.36) + uCol2 * (g2 * 0.32);

    // Soft central cosmic glow where new realms bloom
    float r2 = dot(p, p);
    float coreGlow = exp(-r2 * 5.5) * 0.14;
    float3 col = voidCol + neb + mix(uCol0, uCol2, 0.5) * coreGlow;

    // Gentle charging / unlock harmonic ripple
    if (uPulse > 0.005) {
        float r = sqrt(max(r2, 0.0001));
        float dr = (r - (1.0 - uPulse) * 0.95) * 14.0;
        float ring = exp(-(dr * dr)) * uPulse * 0.42;
        col += mix(uCol0, float3(0.85, 0.95, 1.0), 0.5) * ring;
    }

    // Subtle OLED edge vignette for crisp app-icon contrast
    float vig = clamp(1.0 - r2 * 0.55, 0.35, 1.0);
    col *= vig * uNightDim;

    // Film-like anti-banding micro-dither
    float dither = (fract(sin(dot(fragCoord, float2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;
    col = clamp(col + dither, 0.0, 1.0);

    return half4(half3(col), half(uAlpha));
}
"""
    }

    // Realm-harmonized nebula palettes (primary, secondary, accent) in linear-ish sRGB 0..1
    private val realmNebula0 = arrayOf(
        floatArrayOf(0.88f, 0.62f, 0.18f), // 0: Inner Spark (Golden Amber)
        floatArrayOf(0.06f, 0.42f, 0.88f), // 1: Earth (Deep Sapphire)
        floatArrayOf(0.90f, 0.52f, 0.16f), // 2: Solar Rings (Warm Gold)
        floatArrayOf(0.28f, 0.16f, 0.78f), // 3: Spiral Galaxy (Deep Indigo)
        floatArrayOf(0.08f, 0.68f, 0.86f), // 4: Cosmic Web / Neurons (Electric Cyan)
        floatArrayOf(0.12f, 0.72f, 0.68f)  // 5: Quantum Atom (Teal)
    )
    private val realmNebula1 = arrayOf(
        floatArrayOf(0.10f, 0.66f, 0.74f), // 0: Inner Spark (Cyan-Teal)
        floatArrayOf(0.08f, 0.72f, 0.66f), // 1: Earth (Aurora Emerald)
        floatArrayOf(0.68f, 0.22f, 0.48f), // 2: Solar Rings (Rose-Plum)
        floatArrayOf(0.76f, 0.20f, 0.62f), // 3: Spiral Galaxy (Magenta-Rose)
        floatArrayOf(0.56f, 0.18f, 0.88f), // 4: Cosmic Web (Amethyst Violet)
        floatArrayOf(0.74f, 0.24f, 0.64f)  // 5: Quantum Atom (Violet-Rose)
    )
    private val realmNebula2 = arrayOf(
        floatArrayOf(0.54f, 0.22f, 0.78f), // 0: Inner Spark (Mystic Violet)
        floatArrayOf(0.24f, 0.22f, 0.72f), // 1: Earth (Midnight Blue)
        floatArrayOf(0.18f, 0.36f, 0.82f), // 2: Solar Rings (Deep Space Blue)
        floatArrayOf(0.92f, 0.64f, 0.24f), // 3: Spiral Galaxy (Core Gold)
        floatArrayOf(0.92f, 0.70f, 0.28f), // 4: Cosmic Web (Synapse Gold)
        floatArrayOf(0.94f, 0.72f, 0.24f)  // 5: Quantum Atom (Nucleus Gold)
    )

    // Continuous time & infinite loop phase
    private var totalTime = 0f
    private var loopPhase = 0.85f // Start gracefully entering Earth from Inner Spark
    private var targetJumpPhase = 0f
    private var unlockImpulseVel = 0f
    private var chargeRipple = 0f
    private var lastShuffleSeed = -1

    // Smooth parallax inputs
    private var smoothPage = 0f
    private var smoothTiltX = 0f
    private var smoothTiltY = 0f

    // Song-Soul tinting (subtle harmonic memory of recently played music)
    private var songPrimary = floatArrayOf(0.22f, 0.74f, 0.97f)
    private var songSecondary = floatArrayOf(0.58f, 0.24f, 0.86f)
    private var songAccent = floatArrayOf(0.95f, 0.72f, 0.28f)
    private var songBlend = 0f
    private var songReleasing = false

    // Current blended nebula colors (also used for WallpaperColors & accent queries)
    private val curCol0 = floatArrayOf(0.12f, 0.45f, 0.88f)
    private val curCol1 = floatArrayOf(0.45f, 0.20f, 0.78f)
    private val curCol2 = floatArrayOf(0.90f, 0.65f, 0.24f)

    // AGSL shader state (API 33+)
    private var runtimeShader: RuntimeShader? = null
    private var shaderInitAttempted = false
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Reusable drawing paints (zero allocations in draw)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val clipCirclePath = Path().apply { addCircle(0f, 0f, 100f, Path.Direction.CW) }
    private val tempRect = RectF()

    // Precomputed starfield arrays (zero GC)
    private val starAngle = FloatArray(STAR_COUNT)
    private val starBaseZ = FloatArray(STAR_COUNT)
    private val starSize = FloatArray(STAR_COUNT)
    private val starPhase = FloatArray(STAR_COUNT)
    private val starColor = IntArray(STAR_COUNT)

    // Precomputed Realm 0: Iris filament trig
    private val irisCos = FloatArray(36)
    private val irisSin = FloatArray(36)
    private val irisLen = FloatArray(36)

    // Precomputed Realm 3: Spiral galaxy dust puffs & embedded stars
    private val galDustX = FloatArray(64)
    private val galDustY = FloatArray(64)
    private val galDustR = FloatArray(64)
    private val galDustCol = IntArray(64)
    private val galStarX = FloatArray(84)
    private val galStarY = FloatArray(84)
    private val galStarR = FloatArray(84)
    private val galStarCol = IntArray(84)

    // Precomputed Realm 4: Cosmic Web / Neural Universe nodes & connections
    private val webNodeX = FloatArray(18)
    private val webNodeY = FloatArray(18)
    private val webNodeR = FloatArray(18)
    private val webNodeCol = IntArray(18)
    private val webEdgeA = IntArray(32)
    private val webEdgeB = IntArray(32)
    private val webEdgeCount: Int

    // Pre-allocated unit-space (R = 100f) gradients — infinitely sharp at any zoom scale!
    private val unitIrisOuterGrad = RadialGradient(
        0f, 0f, 145f,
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
    private val unitEarthLandGrad1 = RadialGradient(
        -22f, -14f, 54f,
        intArrayOf(0xAA10B981.toInt(), 0x66059669.toInt(), 0x00047857),
        floatArrayOf(0.0f, 0.55f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitEarthLandGrad2 = RadialGradient(
        30f, 20f, 48f,
        intArrayOf(0x9934D399.toInt(), 0x550D9488.toInt(), 0x000F766E),
        floatArrayOf(0.0f, 0.55f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitEarthShadowGrad = LinearGradient(
        -60f, -60f, 92f, 92f,
        intArrayOf(0x00000000, 0x22020617, 0xCC020617.toInt()),
        floatArrayOf(0.0f, 0.52f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitSunCoronaGrad = RadialGradient(
        0f, 0f, 155f,
        intArrayOf(0xFFFFFBEB.toInt(), 0xEEFBBF24.toInt(), 0x99F97316.toInt(), 0x33EC4899.toInt(), 0x00000000),
        floatArrayOf(0.0f, 0.24f, 0.48f, 0.74f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitSaturnSphereGrad = RadialGradient(
        -20f, -22f, 92f,
        intArrayOf(0xFFFDE68A.toInt(), 0xFFD97706.toInt(), 0xFF7C2D12.toInt(), 0xFF1E1B4B.toInt()),
        floatArrayOf(0.0f, 0.40f, 0.78f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitGalaxyHaloGrad = RadialGradient(
        0f, 0f, 168f,
        intArrayOf(0xAA6366F1.toInt(), 0x668B5CF6.toInt(), 0x33EC4899.toInt(), 0x00000000),
        floatArrayOf(0.0f, 0.35f, 0.68f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitGalaxyCoreGrad = RadialGradient(
        0f, 0f, 56f,
        intArrayOf(0xFFFFFFFF.toInt(), 0xFFFDE68A.toInt(), 0xBBF59E0B.toInt(), 0x44A855F7.toInt(), 0x00000000),
        floatArrayOf(0.0f, 0.22f, 0.48f, 0.76f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitAtomCloudGrad = RadialGradient(
        0f, 0f, 145f,
        intArrayOf(0x9922D3EE.toInt(), 0x55A855F7.toInt(), 0x22F59E0B.toInt(), 0x00000000),
        floatArrayOf(0.0f, 0.38f, 0.70f, 1.0f),
        Shader.TileMode.CLAMP
    )
    private val unitNucleusGrad = RadialGradient(
        0f, 0f, 40f,
        intArrayOf(0xFFFFFFFF.toInt(), 0xFFFDE047.toInt(), 0xCC22D3EE.toInt(), 0x00000000),
        floatArrayOf(0.0f, 0.32f, 0.65f, 1.0f),
        Shader.TileMode.CLAMP
    )

    init {
        // Deterministic pseudo-random generator for organic starfield, galaxy, and cosmic web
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
            starSize[i] = 0.85f + nextFloat() * 1.95f
            starPhase[i] = nextFloat() * (2.0 * PI).toFloat()
            starColor[i] = starPalette[i % starPalette.size]
        }

        // Realm 0: 36 sacred iris light filaments
        for (i in 0 until 36) {
            val a = (i / 36.0f) * (2.0 * PI).toFloat()
            irisCos[i] = cos(a)
            irisSin[i] = sin(a)
            irisLen[i] = 74f + (if (i % 2 == 0) 26f else 12f) + nextFloat() * 14f
        }

        // Realm 3: 4 logarithmic spiral arms (dust puffs + embedded stars)
        val dustPalette = intArrayOf(
            0x5538BDF8, 0x55818CF8, 0x48C084FC, 0x44F472B6, 0x4CFBBF24
        )
        for (i in 0 until 64) {
            val arm = i % 4
            val t = (i / 4) / 16.0f // 0..1 along arm
            val radius = 18f + t * 116f
            val angle = arm * (PI.toFloat() * 0.5f) + t * 3.15f + (nextFloat() - 0.5f) * 0.28f
            galDustX[i] = cos(angle) * radius
            galDustY[i] = sin(angle) * radius
            galDustR[i] = 16f + (1f - t * 0.45f) * 20f
            galDustCol[i] = dustPalette[(arm + (t * 3).toInt()) % dustPalette.size]
        }
        for (i in 0 until 84) {
            val arm = i % 4
            val t = (i / 4) / 21.0f
            val radius = 16f + t * 124f + (nextFloat() - 0.5f) * 14f
            val angle = arm * (PI.toFloat() * 0.5f) + t * 3.35f + (nextFloat() - 0.5f) * 0.55f
            galStarX[i] = cos(angle) * radius
            galStarY[i] = sin(angle) * radius
            galStarR[i] = 1.2f + nextFloat() * 2.1f
            galStarCol[i] = starPalette[i % starPalette.size]
        }

        // Realm 4: Cosmic Web / Neural Universe (18 nodes: center gateway + inner ring + outer web)
        val nodePalette = intArrayOf(
            0xFF38BDF8.toInt(), 0xFFA855F7.toInt(), 0xFF22D3EE.toInt(),
            0xFFFBBF24.toInt(), 0xFFF472B6.toInt()
        )
        webNodeX[0] = 0f
        webNodeY[0] = 0f
        webNodeR[0] = 11f
        webNodeCol[0] = 0xFF38BDF8.toInt()
        for (i in 1..6) {
            val a = ((i - 1) / 6.0f) * (2.0 * PI).toFloat() + (nextFloat() - 0.5f) * 0.25f
            val r = 48f + nextFloat() * 18f
            webNodeX[i] = cos(a) * r
            webNodeY[i] = sin(a) * r
            webNodeR[i] = 6.5f + nextFloat() * 3.5f
            webNodeCol[i] = nodePalette[i % nodePalette.size]
        }
        for (i in 7..17) {
            val a = ((i - 7) / 11.0f) * (2.0 * PI).toFloat() + (nextFloat() - 0.5f) * 0.22f
            val r = 98f + nextFloat() * 36f
            webNodeX[i] = cos(a) * r
            webNodeY[i] = sin(a) * r
            webNodeR[i] = 5.0f + nextFloat() * 4.0f
            webNodeCol[i] = nodePalette[i % nodePalette.size]
        }
        var ec = 0
        // Connect center to all 6 inner synapse/supercluster nodes
        for (i in 1..6) {
            if (ec < 32) {
                webEdgeA[ec] = 0; webEdgeB[ec] = i; ec++
            }
        }
        // Connect inner ring neighbors
        for (i in 1..6) {
            if (ec < 32) {
                webEdgeA[ec] = i; webEdgeB[ec] = if (i == 6) 1 else i + 1; ec++
            }
        }
        // Connect outer nodes to nearest inner node & adjacent outer nodes
        for (i in 7..17) {
            var bestInner = 1
            var bestDist = Float.MAX_VALUE
            for (j in 1..6) {
                val dx = webNodeX[i] - webNodeX[j]
                val dy = webNodeY[i] - webNodeY[j]
                val d2 = dx * dx + dy * dy
                if (d2 < bestDist) {
                    bestDist = d2
                    bestInner = j
                }
            }
            if (ec < 32) {
                webEdgeA[ec] = bestInner; webEdgeB[ec] = i; ec++
            }
            if (ec < 32 && i % 2 == 1) {
                webEdgeA[ec] = i; webEdgeB[ec] = if (i == 17) 7 else i + 1; ec++
            }
        }
        webEdgeCount = ec
    }

    fun seedFromMusicArt(art: ProcessedArt?) {
        if (art == null) return
        songPrimary = intToRgb(art.primaryGlowColor)
        songSecondary = intToRgb(art.secondaryGlowColor)
        songAccent = intToRgb(art.lyricAccentColor)
        songBlend = 0.42f
        songReleasing = false
    }

    fun beginSongSoulRelease() {
        songReleasing = true
    }

    fun nudgeFreshOnUnlock() {
        // Gentle forward cosmic warp-glide on unlock (steps smoothly deeper into the universe)
        unlockImpulseVel = (unlockImpulseVel + 0.55f).coerceAtMost(0.95f)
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

        // Handle Quick Settings tile tap -> glide smoothly to the next cosmic realm
        if (lastShuffleSeed != -1 && config.paletteShuffleSeed != lastShuffleSeed) {
            targetJumpPhase += 1.0f
        }
        lastShuffleSeed = config.paletteShuffleSeed

        // Continuous meditative inward zoom + smooth unlock/tile glide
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

        // Smooth charging ripple decay
        if (chargeRipple > 0f) {
            chargeRipple = (chargeRipple - dt * 0.72f).coerceAtLeast(0f)
        }

        // Smooth Song-Soul release back to pure cosmic colors over ~25s
        if (songReleasing && songBlend > 0f) {
            songBlend = (songBlend - dt * 0.018f).coerceAtLeast(0f)
        }

        // Smooth gyro & page swipe parallax
        val pLerp = 1f - exp(-dt * 9.0f)
        smoothPage += (targetPageOffset - smoothPage) * pLerp
        val tLerp = 1f - exp(-dt * 4.5f)
        val tX = if (config.tiltShimmer) rawTiltX else 0f
        val tY = if (config.tiltShimmer) rawTiltY else 0f
        smoothTiltX += (tX - smoothTiltX) * tLerp
        smoothTiltY += (tY - smoothTiltY) * tLerp

        // Blend current realm nebula colors smoothly across cyclic boundary
        val idx0 = loopPhase.toInt().coerceIn(0, REALM_COUNT - 1)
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

        // 1. Deep OLED cosmic nebula backdrop (AGSL on API 33+, gradient fallback on API 31-32)
        drawNebulaBackdrop(canvas, width, height, nightDim, alphaF)

        val cx = width * 0.5f + smoothPage * width * 0.045f + smoothTiltX * width * 0.032f
        val cy = height * 0.48f + smoothTiltY * height * 0.028f
        val minDim = minOf(width, height).toFloat()

        // 2. Continuous logarithmic 3D starfield flying toward the viewer
        drawLogarithmicStarfield(canvas, cx, cy, minDim, nightDim, alphaF)

        // 3. The 6-Realm Infinite Logarithmic Ouroboros (only 2-3 active shells drawn per frame)
        // Draw back-to-front: smallest/emerging realms first, largest/leaving realms on top
        val heroBaseRadius = minDim * 0.34f
        for (pass in 0 until REALM_COUNT) {
            // Order from smallest d (emerging at center) to largest d (expanding past edges)
            // Compute realm index from current loopPhase
            val realmIdx = ((loopPhase.toInt() + 2 - pass) % REALM_COUNT + REALM_COUNT) % REALM_COUNT
            val d = wrapSigned(loopPhase - realmIdx.toFloat(), REALM_COUNT.toFloat())
            if (d < -VISIBLE_HALF_SPAN || d > VISIBLE_HALF_SPAN) continue

            val fadeIn = smoothstep(-VISIBLE_HALF_SPAN, -0.35f, d)
            val fadeOut = 1f - smoothstep(0.55f, VISIBLE_HALF_SPAN, d)
            val realmAlpha = (fadeIn * fadeOut * alphaF * nightDim).coerceIn(0f, 1f)
            if (realmAlpha <= 0.008f) continue

            val expScale = exp(d * ZOOM_RATE)
            val unitScale = (heroBaseRadius / 100f) * expScale
            // Depth-coupled parallax (closer/larger realms shift slightly more with tilt)
            val depthFactor = (0.4f + 0.6f * ((d + VISIBLE_HALF_SPAN) / (2f * VISIBLE_HALF_SPAN))).coerceIn(0.3f, 1.3f)
            val rcx = cx + smoothTiltX * minDim * 0.035f * depthFactor + smoothPage * minDim * 0.03f * depthFactor
            val rcy = cy + smoothTiltY * minDim * 0.030f * depthFactor

            canvas.save()
            canvas.translate(rcx, rcy)
            canvas.scale(unitScale, unitScale)

            when (realmIdx) {
                0 -> drawRealmInnerSpark(canvas, realmAlpha, d)
                1 -> drawRealmEarth(canvas, realmAlpha, d)
                2 -> drawRealmSolarRings(canvas, realmAlpha, d)
                3 -> drawRealmSpiralGalaxy(canvas, realmAlpha, d)
                4 -> drawRealmCosmicWeb(canvas, realmAlpha, d)
                5 -> drawRealmQuantumAtom(canvas, realmAlpha, d)
            }

            canvas.restore()
        }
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
                val t = totalTime * 0.35f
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
        // Crisp OLED fallback for Android 12 (API 31-32)
        fallbackPaint.shader = null
        fallbackPaint.color = Color.argb((alphaF * 255).toInt(), 3, 5, 14)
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
        val scroll = loopPhase * 0.42f
        for (i in 0 until STAR_COUNT) {
            val z = (starBaseZ[i] + scroll) % 1.0f
            val r = minDim * 0.022f * exp(z * 3.85f)
            val px = cx + cos(starAngle[i]) * r + smoothTiltX * minDim * 0.06f * z
            val py = cy + sin(starAngle[i]) * r + smoothTiltY * minDim * 0.05f * z

            val fadeIn = smoothstep(0.0f, 0.18f, z)
            val fadeOut = 1f - smoothstep(0.82f, 1.0f, z)
            val twinkle = 0.70f + 0.30f * sin(totalTime * 2.2f + starPhase[i])
            val a = (fadeIn * fadeOut * twinkle * nightDim * alphaF * 225f).toInt().coerceIn(0, 255)
            if (a <= 4) continue

            starPaint.color = (starColor[i] and 0x00FFFFFF) or (a shl 24)
            val rad = starSize[i] * (0.45f + 1.15f * z)
            canvas.drawCircle(px, py, rad, starPaint)
        }
    }

    // ==================== REALM 0: INNER SPARK / LUMINOUS IRIS (BINDU) ====================
    private fun drawRealmInnerSpark(canvas: Canvas, alpha: Float, d: Float) {
        val a255 = (alpha * 255f).toInt().coerceIn(0, 255)
        canvas.rotate(totalTime * 3.2f)

        // Outer golden-cyan iris corona
        fillPaint.shader = unitIrisOuterGrad
        fillPaint.alpha = a255
        canvas.drawCircle(0f, 0f, 145f, fillPaint)

        // 36 breathing sacred radial iris filaments
        strokePaint.shader = null
        val breath = 1f + 0.04f * sin(totalTime * 1.8f)
        for (i in 0 until 36) {
            val isGold = (i % 3 != 0)
            strokePaint.color = if (isGold) 0xFFFBBF24.toInt() else 0xFF38BDF8.toInt()
            strokePaint.alpha = (a255 * (if (i % 2 == 0) 0.55f else 0.32f)).toInt()
            strokePaint.strokeWidth = if (i % 2 == 0) 2.2f else 1.2f
            val r0 = 36f
            val r1 = irisLen[i] * breath
            canvas.drawLine(irisCos[i] * r0, irisSin[i] * r0, irisCos[i] * r1, irisSin[i] * r1, strokePaint)
        }

        // Crisp luminous inner iris ring
        strokePaint.color = 0xFFFDE68A.toInt()
        strokePaint.alpha = (a255 * 0.72f).toInt()
        strokePaint.strokeWidth = 2.6f
        canvas.drawCircle(0f, 0f, 44f, strokePaint)

        // Deep cosmic pupil (where Earth blooms from within!)
        fillPaint.shader = unitPupilGrad
        fillPaint.alpha = a255
        canvas.drawCircle(0f, 0f, 44f, fillPaint)
        fillPaint.shader = null
    }

    // ==================== REALM 1: EARTH & LIVING ATMOSPHERE ====================
    private fun drawRealmEarth(canvas: Canvas, alpha: Float, d: Float) {
        val a255 = (alpha * 255f).toInt().coerceIn(0, 255)

        // Electric-cyan atmospheric Fresnel limb halo
        fillPaint.shader = unitEarthHaloGrad
        fillPaint.alpha = a255
        canvas.drawCircle(0f, 0f, 148f, fillPaint)

        // Clipped globe interior
        canvas.save()
        canvas.clipPath(clipCirclePath)

        // Deep sapphire ocean sphere
        fillPaint.shader = unitEarthOceanGrad
        fillPaint.alpha = a255
        canvas.drawCircle(0f, 0f, 100f, fillPaint)

        // Gently drifting painterly emerald-teal land glows
        val drift = sin(totalTime * 0.16f) * 14f
        canvas.save()
        canvas.translate(drift, 0f)
        fillPaint.shader = unitEarthLandGrad1
        fillPaint.alpha = (a255 * 0.85f).toInt()
        canvas.drawCircle(-22f, -14f, 54f, fillPaint)

        fillPaint.shader = unitEarthLandGrad2
        fillPaint.alpha = (a255 * 0.80f).toInt()
        canvas.drawCircle(30f, 20f, 48f, fillPaint)
        canvas.restore()

        // Translucent ivory-silver swirling cloud bands
        strokePaint.shader = null
        strokePaint.color = 0xFFE0F2FE.toInt()
        for (i in 0..4) {
            val yOff = -58f + i * 28f
            val wave = sin(totalTime * 0.28f + i * 1.3f) * 12f
            strokePaint.alpha = (a255 * (0.34f - abs(i - 2) * 0.05f)).toInt().coerceIn(0, 255)
            strokePaint.strokeWidth = 7.5f - abs(i - 2) * 1.1f
            tempRect.set(-96f + wave, yOff - 16f, 96f + wave, yOff + 24f)
            canvas.drawArc(tempRect, 15f + i * 7f, 125f, false, strokePaint)
        }

        // Polar aurora ribbons (north emerald-cyan, south violet-cyan)
        strokePaint.color = 0xFF34D399.toInt()
        strokePaint.alpha = (a255 * 0.65f).toInt()
        strokePaint.strokeWidth = 4.2f
        tempRect.set(-54f, -94f, 54f, -54f)
        canvas.drawArc(tempRect, 195f, 150f, false, strokePaint)

        strokePaint.color = 0xFFA78BFA.toInt()
        strokePaint.alpha = (a255 * 0.55f).toInt()
        strokePaint.strokeWidth = 3.6f
        tempRect.set(-48f, 58f, 48f, 94f)
        canvas.drawArc(tempRect, 15f, 150f, false, strokePaint)

        // 3D spherical crescent night shadow
        fillPaint.shader = unitEarthShadowGrad
        fillPaint.alpha = a255
        canvas.drawCircle(0f, 0f, 100f, fillPaint)
        fillPaint.shader = null
        canvas.restore()

        // Crisp sunlit atmospheric rim highlight
        strokePaint.color = 0xFF7DD3FC.toInt()
        strokePaint.alpha = (a255 * 0.68f).toInt()
        strokePaint.strokeWidth = 2.4f
        canvas.drawCircle(0f, 0f, 100f, strokePaint)
    }

    // ==================== REALM 2: RINGED SOLAR WORLDS ====================
    private fun drawRealmSolarRings(canvas: Canvas, alpha: Float, d: Float) {
        val a255 = (alpha * 255f).toInt().coerceIn(0, 255)

        // Warm golden solar corona behind the ringed world
        fillPaint.shader = unitSunCoronaGrad
        fillPaint.alpha = (a255 * 0.72f).toInt()
        canvas.drawCircle(0f, 0f, 155f, fillPaint)
        fillPaint.shader = null

        canvas.save()
        canvas.rotate(-22f + sin(totalTime * 0.25f) * 3f)

        // Back half of tilted crystalline rings (behind sphere)
        drawPlanetaryRingHalf(canvas, a255, startAngle = 180f, sweepAngle = 180f)

        // Luminous amber-rose gas giant sphere
        fillPaint.shader = unitSaturnSphereGrad
        fillPaint.alpha = a255
        canvas.drawCircle(0f, 0f, 56f, fillPaint)
        fillPaint.shader = null

        // Front half of tilted crystalline rings (in front of sphere for 3D depth!)
        drawPlanetaryRingHalf(canvas, a255, startAngle = 0f, sweepAngle = 180f)

        // 3 glowing moons orbiting along the tilted plane
        val moonColors = intArrayOf(0xFFFEF3C7.toInt(), 0xFFBAE6FD.toInt(), 0xFFFBCFE8.toInt())
        val moonRadii = floatArrayOf(118f, 146f, 168f)
        val moonSpeeds = floatArrayOf(0.55f, -0.38f, 0.26f)
        for (m in 0..2) {
            val ang = totalTime * moonSpeeds[m] + m * 2.1f
            val mx = cos(ang) * moonRadii[m]
            val my = sin(ang) * moonRadii[m] * 0.34f
            fillPaint.color = moonColors[m]
            fillPaint.alpha = (a255 * 0.90f).toInt()
            canvas.drawCircle(mx, my, 4.2f - m * 0.6f, fillPaint)
            fillPaint.alpha = (a255 * 0.28f).toInt()
            canvas.drawCircle(mx, my, 10.5f - m * 1.4f, fillPaint)
        }

        canvas.restore()
    }

    private fun drawPlanetaryRingHalf(canvas: Canvas, a255: Int, startAngle: Float, sweepAngle: Float) {
        strokePaint.shader = null
        val ringRx = floatArrayOf(92f, 114f, 136f)
        val ringRy = floatArrayOf(30f, 38f, 46f)
        val ringW = floatArrayOf(7.5f, 11.0f, 5.2f)
        val ringCol = intArrayOf(0xFFFDE68A.toInt(), 0xFFF59E0B.toInt(), 0xFF7DD3FC.toInt())
        val ringOp = floatArrayOf(0.68f, 0.52f, 0.44f)
        for (r in 0..2) {
            strokePaint.color = ringCol[r]
            strokePaint.alpha = (a255 * ringOp[r]).toInt().coerceIn(0, 255)
            strokePaint.strokeWidth = ringW[r]
            tempRect.set(-ringRx[r], -ringRy[r], ringRx[r], ringRy[r])
            canvas.drawArc(tempRect, startAngle, sweepAngle, false, strokePaint)
        }
    }

    // ==================== REALM 3: SPIRAL MILKY WAY GALAXY ====================
    private fun drawRealmSpiralGalaxy(canvas: Canvas, alpha: Float, d: Float) {
        val a255 = (alpha * 255f).toInt().coerceIn(0, 255)

        canvas.save()
        canvas.rotate(-18f)
        canvas.scale(1.0f, 0.68f) // Perspective tilt of galactic disk
        canvas.rotate(totalTime * 4.5f)

        // Deep violet-indigo galactic halo
        fillPaint.shader = unitGalaxyHaloGrad
        fillPaint.alpha = (a255 * 0.85f).toInt()
        canvas.drawCircle(0f, 0f, 168f, fillPaint)
        fillPaint.shader = null

        // 4 sweeping luminous spiral arms (dust puffs)
        for (i in 0 until 64) {
            val baseCol = galDustCol[i]
            val baseA = (baseCol ushr 24) and 0xFF
            fillPaint.color = (baseCol and 0x00FFFFFF) or (((baseA * alpha).toInt().coerceIn(0, 255)) shl 24)
            canvas.drawCircle(galDustX[i], galDustY[i], galDustR[i], fillPaint)
        }

        // Embedded crisp star clusters along spiral arms
        for (i in 0 until 84) {
            val tw = 0.65f + 0.35f * sin(totalTime * 3.0f + i * 0.7f)
            val sa = (a255 * tw * 0.92f).toInt().coerceIn(0, 255)
            fillPaint.color = (galStarCol[i] and 0x00FFFFFF) or (sa shl 24)
            canvas.drawCircle(galStarX[i], galStarY[i], galStarR[i], fillPaint)
        }

        // Blazing warm-gold galactic core
        fillPaint.shader = unitGalaxyCoreGrad
        fillPaint.alpha = a255
        canvas.drawCircle(0f, 0f, 56f, fillPaint)
        fillPaint.shader = null

        canvas.restore()
    }

    // ==================== REALM 4: COSMIC WEB / NEURAL UNIVERSE ====================
    private fun drawRealmCosmicWeb(canvas: Canvas, alpha: Float, d: Float) {
        val a255 = (alpha * 255f).toInt().coerceIn(0, 255)
        canvas.rotate(totalTime * 1.8f)

        strokePaint.shader = null
        // Pass 1: Soft wide violet-cyan cosmic filament aura
        strokePaint.color = 0xFF8B5CF6.toInt()
        strokePaint.alpha = (a255 * 0.28f).toInt()
        strokePaint.strokeWidth = 6.5f
        for (e in 0 until webEdgeCount) {
            val a = webEdgeA[e]; val b = webEdgeB[e]
            canvas.drawLine(webNodeX[a], webNodeY[a], webNodeX[b], webNodeY[b], strokePaint)
        }

        // Pass 2: Crisp glowing cyan neural-cosmic core filaments
        strokePaint.color = 0xFF38BDF8.toInt()
        strokePaint.alpha = (a255 * 0.68f).toInt()
        strokePaint.strokeWidth = 1.8f
        for (e in 0 until webEdgeCount) {
            val a = webEdgeA[e]; val b = webEdgeB[e]
            canvas.drawLine(webNodeX[a], webNodeY[a], webNodeX[b], webNodeY[b], strokePaint)
        }

        // Pass 3: Bioluminescent synaptic / galactic energy pulses gliding along filaments!
        fillPaint.shader = null
        for (e in 0 until webEdgeCount) {
            val a = webEdgeA[e]; val b = webEdgeB[e]
            val pulseT = (totalTime * (0.42f + (e % 5) * 0.08f) + e * 0.31f) % 1.0f
            val px = lerp(webNodeX[a], webNodeX[b], pulseT)
            val py = lerp(webNodeY[a], webNodeY[b], pulseT)
            fillPaint.color = if (e % 2 == 0) 0xFFFEF08A.toInt() else 0xFF67E8F9.toInt()
            fillPaint.alpha = (a255 * 0.90f).toInt()
            canvas.drawCircle(px, py, 2.8f, fillPaint)
            fillPaint.alpha = (a255 * 0.30f).toInt()
            canvas.drawCircle(px, py, 7.0f, fillPaint)
        }

        // Pass 4: Glowing supercluster / neuron cell bodies
        for (i in 0 until 18) {
            val pulse = 1f + 0.14f * sin(totalTime * 2.4f + i * 0.9f)
            val r = webNodeR[i] * pulse
            fillPaint.color = webNodeCol[i]
            fillPaint.alpha = (a255 * 0.28f).toInt()
            canvas.drawCircle(webNodeX[i], webNodeY[i], r * 2.4f, fillPaint)
            fillPaint.alpha = (a255 * 0.85f).toInt()
            canvas.drawCircle(webNodeX[i], webNodeY[i], r * 0.9f, fillPaint)
            fillPaint.color = 0xFFFFFFFF.toInt()
            fillPaint.alpha = (a255 * 0.92f).toInt()
            canvas.drawCircle(webNodeX[i], webNodeY[i], r * 0.38f, fillPaint)
        }
    }

    // ==================== REALM 5: QUANTUM ATOM & SACRED ORBITALS ====================
    private fun drawRealmQuantumAtom(canvas: Canvas, alpha: Float, d: Float) {
        val a255 = (alpha * 255f).toInt().coerceIn(0, 255)

        // Soft quantum probability cloud
        fillPaint.shader = unitAtomCloudGrad
        fillPaint.alpha = (a255 * 0.72f).toInt()
        canvas.drawCircle(0f, 0f, 145f, fillPaint)
        fillPaint.shader = null

        val orbitColors = intArrayOf(0xFF22D3EE.toInt(), 0xFFF472B6.toInt(), 0xFFFBBF24.toInt())
        val orbitTilts = floatArrayOf(0f, 60f, 120f)
        val orbitSpeeds = floatArrayOf(1.65f, -1.35f, 1.95f)

        strokePaint.shader = null
        for (o in 0..2) {
            canvas.save()
            canvas.rotate(orbitTilts[o] + totalTime * 5.0f)

            // Soft outer orbital halo
            strokePaint.color = orbitColors[o]
            strokePaint.alpha = (a255 * 0.28f).toInt()
            strokePaint.strokeWidth = 7.5f
            tempRect.set(-122f, -44f, 122f, 44f)
            canvas.drawOval(tempRect, strokePaint)

            // Crisp luminous orbital track
            strokePaint.alpha = (a255 * 0.82f).toInt()
            strokePaint.strokeWidth = 2.2f
            canvas.drawOval(tempRect, strokePaint)

            // Orbiting glowing electron + subtle trailing sparks
            val eAng = totalTime * orbitSpeeds[o] + o * 2.09f
            for (trail in 2 downTo 0) {
                val ta = eAng - trail * 0.18f * (if (orbitSpeeds[o] > 0) 1f else -1f)
                val ex = cos(ta) * 122f
                val ey = sin(ta) * 44f
                val tFactor = 1f - trail * 0.30f
                fillPaint.color = orbitColors[o]
                fillPaint.alpha = (a255 * 0.36f * tFactor).toInt()
                canvas.drawCircle(ex, ey, 11.5f * tFactor, fillPaint)
                fillPaint.color = 0xFFFFFFFF.toInt()
                fillPaint.alpha = (a255 * 0.95f * tFactor).toInt()
                canvas.drawCircle(ex, ey, 4.2f * tFactor, fillPaint)
            }

            canvas.restore()
        }

        // Radiant golden-cyan nucleus — seamlessly blooms back into Realm 0 (Inner Spark)!
        fillPaint.shader = unitNucleusGrad
        fillPaint.alpha = a255
        canvas.drawCircle(0f, 0f, 40f, fillPaint)
        fillPaint.shader = null
    }

    // ==================== WALLPAPER COLORS & UTILITIES ====================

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
