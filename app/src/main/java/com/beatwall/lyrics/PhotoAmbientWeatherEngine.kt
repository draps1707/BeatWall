package com.beatwall.lyrics

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * BeatWall v20.0 — Hybrid AGSL + Vector Photo Ambient Weather Engine
 *
 * Brings Samsung Photo Ambient & Google Pixel Live Weather realism to every 4K photo:
 *   - Pass 1 (AGSL RuntimeShader on Android 13+, ~0.35 ms):
 *       * True Rain-on-Glass Refraction: physically bends & magnifies your actual 4K photo
 *         pixels inside sliding teardrops & trailing micro-beads while keeping dry glass 100% sharp.
 *       * Volumetric Lower-Third Fog, Diagonal Morning Sun God-Rays, Golden Hour Warmth,
 *         Blue Hour Twilight, and Drifting Cloud Veils.
 *   - Pass 2 (Zero-Allocation Vector Canvas Particles, ~0.12 ms):
 *       * 3-depth wind-slanted rain streaks + upper-rim sheet lightning (Storm).
 *       * 3-depth wind-swaying bokeh snowflakes (Snow).
 *       * Sunlit floating dust motes (Morning Sun), upper-sky twinkling stars + shooting stars
 *         (Clear Night / Meteor Showers), and tumbling Spring Petals & Autumn Leaves.
 *   - Photo-Aware Tinting: softly blends ~20% of the active photo's real accent palette into
 *     weather highlights so every effect belongs naturally inside the photograph.
 */
class PhotoAmbientWeatherEngine {

    companion object {
        // Android 13+ AGSL: Real Refractive Raindrops + Sliding Rivulet Micro-Beads on Glass!
        private const val RAIN_GLASS_AGSL = """
            uniform shader photo;
            uniform float2 resolution;
            uniform float time;
            uniform float rainAmount;
            uniform float intensity;
            uniform float4 tintColor;

            float hash12(float2 p) {
                float3 p3 = fract(float3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            // Returns (offsetX, offsetY, dropMask, trailMask) for one organic sliding-droplet grid
            float4 rainLayer(float2 uv, float t, float2 grid, float seedOff) {
                float2 st = uv * grid;
                float colShift = hash12(float2(floor(st.x) + seedOff, 7.13));
                st.y += colShift * 3.7 + t * 0.16;

                float2 id = floor(st);
                float2 gv = fract(st) - 0.5;

                float n = hash12(id + seedOff);
                float tLocal = t * (0.42 + n * 0.32) + n * 6.28318;

                // Gravity slip-stick motion: rests, swells, then accelerates downward!
                float y = -sin(tLocal + sin(tLocal + sin(tLocal) * 0.45)) * 0.40;
                float x = (n - 0.5) * 0.62;
                x += (0.35 - abs(x)) * sin(3.0 * gv.y + n * 6.28) * 0.28;

                float2 aspect = float2(1.0, grid.x / grid.y);
                float2 d = (gv - float2(x, y)) * aspect;
                d.y *= (d.y > 0.0) ? 0.78 : 1.15;
                float dist = length(d);
                float dropR = 0.19 + 0.06 * n;
                float drop = 1.0 - smoothstep(dropR * 0.32, dropR, dist);

                // Trailing column of tiny spherical micro-beads left behind the sliding drop
                float2 trailGv = gv - float2(x, y);
                float trailY = fract(trailGv.y * 7.0) - 0.5;
                float2 td = float2(trailGv.x, trailY / 7.0) * aspect;
                float trailFade = smoothstep(-0.46, y, gv.y) * (1.0 - smoothstep(y - 0.04, y + 0.02, gv.y));
                float trail = (1.0 - smoothstep(0.015, 0.055, length(td))) * trailFade * 0.65;

                // Analytic convex lens normal for crisp photo refraction
                float2 nrm = d * drop * 2.4 + td * trail * 1.4;
                return float4(nrm.x, nrm.y, drop, trail);
            }

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / max(resolution, float2(1.0, 1.0));
                float t = time * 0.85;

                float4 l1 = rainLayer(uv, t, float2(5.5, 2.2), 1.7);
                float4 l2 = rainLayer(uv + float2(0.37, 0.19), t * 0.72, float2(9.5, 4.2), 13.4);

                float mask = clamp(l1.z + l1.w + (l2.z + l2.w) * 0.72, 0.0, 1.0) * rainAmount;
                if (mask <= 0.001) {
                    return photo.eval(fragCoord);
                }
                float2 offset = (l1.xy + l2.xy * 0.65) * rainAmount * intensity * 46.0;

                // Refract the real 4K photo pixels inside droplets; dry glass stays 100% pixel-sharp!
                float2 samplePos = clamp(fragCoord - offset, float2(0.0, 0.0), resolution - float2(1.0, 1.0));
                half4 col = photo.eval(samplePos);

                // Subtle Fresnel specular catchlight on each water droplet
                float spec = clamp(dot(normalize(offset + float2(0.001, 0.001)), float2(-0.55, -0.83)), 0.0, 1.0);
                float rim = smoothstep(0.18, 0.78, mask) * (0.14 + 0.24 * spec) * intensity;
                half3 highlight = mix(half3(0.92, 0.96, 1.0), half3(tintColor.rgb), 0.24);
                col.rgb = clamp(col.rgb + highlight * half(rim), half3(0.0), half3(1.0));
                return col;
            }
        """

        // Android 13+ AGSL: Lightweight 1-Octave Volumetric Fog, Morning Sun God-Rays, Golden/Blue Hour & Clouds
        private const val ATMOSPHERE_AGSL = """
            uniform float2 resolution;
            uniform float time;
            uniform float mode;
            uniform float intensity;
            uniform float4 tintColor;

            float hash(float2 p) {
                return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453123);
            }

            float vnoise(float2 p) {
                float2 i = floor(p);
                float2 f = fract(p);
                f = f * f * (3.0 - 2.0 * f);
                float a = hash(i);
                float b = hash(i + float2(1.0, 0.0));
                float c = hash(i + float2(0.0, 1.0));
                float d = hash(i + float2(1.0, 1.0));
                return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
            }

            half4 main(float2 fragCoord) {
                float2 uv = fragCoord / max(resolution, float2(1.0, 1.0));
                float3 rgb = float3(0.0);
                float a = 0.0;

                if (mode < 1.5) {
                    // 1. Volumetric Winter Fog & Mist (hugs lower 50% so Lock clock stays crisp!)
                    float n1 = vnoise(float2(uv.x * 2.8 + time * 0.055, uv.y * 3.2 - time * 0.015));
                    float n2 = vnoise(float2(uv.x * 5.2 - time * 0.038, uv.y * 4.5 + 3.1));
                    float mist = n1 * 0.62 + n2 * 0.38;
                    float verticalMask = smoothstep(0.32, 0.96, uv.y);
                    float edgeDew = (1.0 - smoothstep(0.0, 0.28, uv.x)) + smoothstep(0.72, 1.0, uv.x);
                    a = (mist * verticalMask * 0.42 + edgeDew * verticalMask * 0.08) * intensity;
                    rgb = mix(float3(0.84, 0.90, 0.96), tintColor.rgb, 0.22);
                } else if (mode < 2.5) {
                    // 2. Morning Sun (crisp angled sunrise god-rays from upper-right corner)
                    float2 origin = float2(0.92, -0.06);
                    float2 d = uv - origin;
                    float dist = length(d);
                    float angle = atan(d.y, d.x);
                    float rays = 0.5 + 0.5 * sin(angle * 11.0 + time * 0.22) * cos(angle * 5.0 - time * 0.14);
                    rays = smoothstep(0.22, 0.92, rays);
                    float falloff = 1.0 - smoothstep(0.08, 1.25, dist);
                    float glow = (1.0 - smoothstep(0.0, 0.68, dist)) * 0.34;
                    a = (rays * falloff * 0.36 + glow) * intensity;
                    rgb = mix(float3(1.0, 0.94, 0.78), tintColor.rgb, 0.18);
                } else if (mode < 3.5) {
                    // 3. Golden Hour (warm amber-peach horizon & lens warmth)
                    float2 origin = float2(0.15, 0.22);
                    float dist = length((uv - origin) * float2(0.85, 1.15));
                    float warmth = 1.0 - smoothstep(0.05, 1.18, dist);
                    float wave = 0.88 + 0.12 * sin(time * 0.35 + uv.x * 3.0);
                    a = warmth * wave * 0.34 * intensity;
                    rgb = mix(float3(1.0, 0.62, 0.28), tintColor.rgb, 0.20);
                } else if (mode < 4.5) {
                    // 4. Blue Hour (deep cobalt-violet twilight framing top & bottom softly)
                    float edge = (1.0 - smoothstep(0.0, 0.55, uv.y)) * 0.65 + smoothstep(0.58, 1.0, uv.y) * 0.55;
                    float shimmer = 0.90 + 0.10 * sin(time * 0.25 + uv.x * 2.5);
                    a = edge * shimmer * 0.30 * intensity;
                    rgb = mix(float3(0.24, 0.38, 0.88), tintColor.rgb, 0.22);
                } else {
                    // 5. Cloudy / Overcast (slow drifting cloud-shadow veils across upper half)
                    float c1 = vnoise(float2(uv.x * 2.2 + time * 0.045, uv.y * 2.8));
                    float c2 = vnoise(float2(uv.x * 4.0 + time * 0.025, uv.y * 3.6 + 4.7));
                    float veil = smoothstep(0.35, 0.85, c1 * 0.65 + c2 * 0.35);
                    float topMask = 1.0 - smoothstep(0.0, 0.72, uv.y);
                    a = veil * topMask * 0.26 * intensity;
                    rgb = mix(float3(0.72, 0.78, 0.86), tintColor.rgb, 0.20);
                }

                a = clamp(a, 0.0, 0.68);
                return half4(half3(rgb * a), half(a));
            }
        """

        private const val RAIN_COUNT = 84
        private const val SNOW_COUNT = 68
        private const val MOTE_COUNT = 28
        private const val STAR_COUNT = 26
        private const val FLORA_COUNT = 20
    }

    private val rainGlassShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        try { RuntimeShader(RAIN_GLASS_AGSL) } catch (_: Throwable) { null }
    } else null

    private val atmosphereShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        try { RuntimeShader(ATMOSPHERE_AGSL) } catch (_: Throwable) { null }
    } else null

    private var cachedPhotoRef: Bitmap? = null
    private var cachedPhotoShader: BitmapShader? = null
    private val shaderMatrix = Matrix()

    private val agslPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cachedFlashH = 0
    private var cachedFlashShader: LinearGradient? = null
    private val nightVignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastVigW = 0
    private var lastVigH = 0
    private var nightVigShader: android.graphics.RadialGradient? = null
    private var cachedTopScrimW = 0
    private var cachedTopScrimH = 0
    private var cachedTopScrimAlpha = -1
    private var cachedTopScrimShader: LinearGradient? = null
    private var cachedMoonW = 0
    private var cachedMoonH = 0
    private var cachedMoonAlpha = -1
    private var cachedMoonShader: android.graphics.RadialGradient? = null
    private var cachedMistW = 0
    private var cachedMistH = 0
    private var cachedMistAlpha = -1
    private var cachedMistShader: LinearGradient? = null
    private val floraPath = Path()
    private val destRect = RectF()

    private val rainX = FloatArray(RAIN_COUNT)
    private val rainY = FloatArray(RAIN_COUNT)
    private val rainSpeed = FloatArray(RAIN_COUNT)
    private val rainLen = FloatArray(RAIN_COUNT)
    private val rainDepth = FloatArray(RAIN_COUNT)

    private val snowX = FloatArray(SNOW_COUNT)
    private val snowY = FloatArray(SNOW_COUNT)
    private val snowR = FloatArray(SNOW_COUNT)
    private val snowSpeed = FloatArray(SNOW_COUNT)
    private val snowPhase = FloatArray(SNOW_COUNT)

    private val moteX = FloatArray(MOTE_COUNT)
    private val moteY = FloatArray(MOTE_COUNT)
    private val moteR = FloatArray(MOTE_COUNT)
    private val motePhase = FloatArray(MOTE_COUNT)

    private val starX = FloatArray(STAR_COUNT)
    private val starY = FloatArray(STAR_COUNT)
    private val starR = FloatArray(STAR_COUNT)
    private val starPhase = FloatArray(STAR_COUNT)

    private val floraX = FloatArray(FLORA_COUNT)
    private val floraY = FloatArray(FLORA_COUNT)
    private val floraSize = FloatArray(FLORA_COUNT)
    private val floraSpeed = FloatArray(FLORA_COUNT)
    private val floraPhase = FloatArray(FLORA_COUNT)
    private val floraHueIdx = IntArray(FLORA_COUNT)

    private var lightningTimer = 4.5f
    private var lightningFlash = 0f
    private var meteorTimer = 11.0f
    private var meteorProg = -1f
    private var meteorStartX = 0.7f
    private var meteorStartY = 0.12f

    private var simTime = 0f
    // BeatWall v27.1 — 30-second cached clock (eliminates 2x per-frame Calendar.getInstance() GC churn!)
    private var lastClockCacheMs = 0L
    private var cachedHourFloat = 12f
    private var cachedHourNow = 12
    private var cachedMonthNow = 0
    private val springPalette = intArrayOf(0xFFFFD6E0.toInt(), 0xFFFFB7C5.toInt(), 0xFFFFF0F5.toInt(), 0xFFFBCFE8.toInt())
    private val autumnPalette = intArrayOf(0xFFE85D04.toInt(), 0xFFD97706.toInt(), 0xFFB91C1C.toInt(), 0xFFF59E0B.toInt())

    private fun refreshClockCacheIfNeeded() {
        val now = SystemClock.elapsedRealtime()
        if (lastClockCacheMs == 0L || now - lastClockCacheMs >= 30_000L) {
            lastClockCacheMs = now
            val cal = Calendar.getInstance()
            cachedHourNow = cal.get(Calendar.HOUR_OF_DAY)
            cachedHourFloat = cachedHourNow + cal.get(Calendar.MINUTE) / 60f
            cachedMonthNow = cal.get(Calendar.MONTH)
        }
    }
    // BeatWall v26.9 — Pre-allocated 3D Gyro Depth Bokeh, Glass Raindrops & Volumetric Sun Shaft pools
    private val depthBokehCount = 14
    private val dbX = FloatArray(depthBokehCount) { ((it * 37 + 13) % 92 + 4) / 100f }
    private val dbY = FloatArray(depthBokehCount) { ((it * 53 + 19) % 86 + 7) / 100f }
    private val dbSize = FloatArray(depthBokehCount) { 0.016f + (it % 4) * 0.011f }
    private val dbPhase = FloatArray(depthBokehCount) { it * 1.13f }
    private val glassDropCount = 16
    private val gdX = FloatArray(glassDropCount) { ((it * 29 + 7) % 90 + 5) / 100f }
    private val gdY = FloatArray(glassDropCount) { ((it * 47 + 11) % 96) / 100f }
    private val gdSpeed = FloatArray(glassDropCount) { 0.018f + (it % 5) * 0.009f }
    private val gdRadius = FloatArray(glassDropCount) { 2.6f + (it % 4) * 1.35f }
    private val godRayPath = Path()
    private val fxScreenXfer = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    private val fxAtmoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    init {
        val rng = Random(20261208L)
        for (i in 0 until RAIN_COUNT) {
            rainX[i] = rng.nextFloat()
            rainY[i] = rng.nextFloat()
            val d = rng.nextFloat()
            rainDepth[i] = d
            rainSpeed[i] = 0.72f + d * 0.95f
            rainLen[i] = 0.022f + d * 0.044f
        }
        for (i in 0 until SNOW_COUNT) {
            snowX[i] = rng.nextFloat()
            snowY[i] = rng.nextFloat()
            val d = rng.nextFloat()
            snowR[i] = 2.2f + d * 6.5f
            snowSpeed[i] = 0.045f + d * 0.085f
            snowPhase[i] = rng.nextFloat() * 6.28318f
        }
        for (i in 0 until MOTE_COUNT) {
            moteX[i] = 0.15f + rng.nextFloat() * 0.85f
            moteY[i] = 0.02f + rng.nextFloat() * 0.62f
            moteR[i] = 2.0f + rng.nextFloat() * 4.5f
            motePhase[i] = rng.nextFloat() * 6.28318f
        }
        for (i in 0 until STAR_COUNT) {
            starX[i] = 0.04f + rng.nextFloat() * 0.92f
            starY[i] = 0.03f + rng.nextFloat() * 0.42f
            starR[i] = 1.3f + rng.nextFloat() * 2.4f
            starPhase[i] = rng.nextFloat() * 6.28318f
        }
        for (i in 0 until FLORA_COUNT) {
            floraX[i] = rng.nextFloat()
            floraY[i] = rng.nextFloat()
            floraSize[i] = 8.0f + rng.nextFloat() * 11.0f
            floraSpeed[i] = 0.065f + rng.nextFloat() * 0.075f
            floraPhase[i] = rng.nextFloat() * 6.28318f
            floraHueIdx[i] = rng.nextInt(4)
        }
    }

    fun resolveAtmosphere(
        cfg: GalleryConfig,
        weather: WeatherState,
        sky: SkySnapshot,
        isLock: Boolean
    ): AmbientAtmosphere? {
        if (cfg.weatherPlacement == WeatherPlacement.OFF) return null
        if (cfg.weatherPlacement == WeatherPlacement.LOCK_ONLY && !isLock) return null
        if (cfg.weatherPreview != AmbientAtmosphere.LIVE) return cfg.weatherPreview

        refreshClockCacheIfNeeded()
        val hour = cachedHourFloat
        val month = cachedMonthNow
        val sunAlt = sky.sunAltDeg
        val wmo = weather.wmoCode
        val winterFogMorning = isWinterFogConditions(weather, month, hour)

        when {
            wmo in 95..99 || weather.sky == SkyWeather.THUNDERSTORM -> return AmbientAtmosphere.STORM
            wmo in 71..77 || wmo in 85..86 -> return AmbientAtmosphere.SNOW
            wmo in 61..67 || wmo in 80..82 || weather.precipMm >= 1.2f -> return AmbientAtmosphere.HEAVY_RAIN
            wmo in 51..57 || weather.sky == SkyWeather.RAIN || weather.precipMm > 0.1f -> return AmbientAtmosphere.DRIZZLE
            // Early winter morning fog (5:00-7:00 AM) or dense fog (<2000 m) anytime
            (winterFogMorning && hour < 7.0f) || wmo in 45..48 || weather.visibilityM < 2000f -> return AmbientAtmosphere.FOG
            // Daytime/twilight overcast only (never grey daytime clouds at midnight!)
            weather.cloudCoverPct >= 80 && sunAlt > -6.0f -> return AmbientAtmosphere.CLOUDY
        }

        return when {
            sunAlt < -8.0f -> AmbientAtmosphere.CLEAR_NIGHT
            sunAlt in -8.0f..0.0f -> AmbientAtmosphere.BLUE_HOUR
            sunAlt in 0.0f..24.0f && hour < 12.0f -> AmbientAtmosphere.MORNING_SUN
            sunAlt in 0.0f..20.0f && hour >= 12.0f -> AmbientAtmosphere.GOLDEN_HOUR
            hour in 12.0f..17.0f && month in Calendar.FEBRUARY..Calendar.APRIL -> AmbientAtmosphere.SPRING_PETALS
            hour in 12.0f..17.0f && month in Calendar.OCTOBER..Calendar.NOVEMBER -> AmbientAtmosphere.AUTUMN_LEAVES
            // Calm midday/afternoon stays crisp & 0-FPS idle (no floating dots, zero battery drain!)
            else -> null
        }
    }

    fun step(dtSec: Float, mode: AmbientAtmosphere?, weather: WeatherState, sky: SkySnapshot, beatBass: Float = 0f, beatMid: Float = 0f, beatHit: Float = 0f) {
        if (mode == null) return
        val dt = dtSec.coerceIn(0.001f, 0.06f)
        simTime += dt

        val windNorm = ((weather.windKmh - 6f) / 30f).coerceIn(-0.6f, 1.2f)
        val windDirSign = if (weather.windDirDeg in 0f..180f) 1f else -1f
        val windTilt = (0.14f + abs(windNorm) * 0.24f) * windDirSign

        when (mode) {
            AmbientAtmosphere.DRIZZLE, AmbientAtmosphere.HEAVY_RAIN, AmbientAtmosphere.STORM -> {
                val bassBoost = 1f + beatBass.coerceIn(0f, 1f) * 0.45f
                val speedMul = when (mode) {
                    AmbientAtmosphere.DRIZZLE -> 0.72f * bassBoost
                    AmbientAtmosphere.STORM -> 1.32f * bassBoost
                    else -> 1.05f * bassBoost
                }
                for (i in 0 until RAIN_COUNT) {
                    rainY[i] += rainSpeed[i] * speedMul * dt
                    rainX[i] += windTilt * rainSpeed[i] * 0.42f * dt
                    if (rainY[i] > 1.08f) {
                        rainY[i] -= 1.16f
                        rainX[i] = (rainX[i] + 0.37f) % 1.0f
                    }
                    if (rainX[i] < -0.1f) rainX[i] += 1.2f
                    if (rainX[i] > 1.1f) rainX[i] -= 1.2f
                }
                if (mode == AmbientAtmosphere.STORM) {
                    lightningTimer -= dt
                    if (lightningTimer <= 0f || (beatHit > 0.72f && lightningTimer < 2.2f && lightningFlash <= 0.05f)) {
                        lightningFlash = 1.0f
                        lightningTimer = 4.2f + Random.nextFloat() * 7.5f
                    }
                    if (lightningFlash > 0f) {
                        lightningFlash = (lightningFlash - dt * 2.6f).coerceAtLeast(0f)
                    }
                } else {
                    lightningFlash = 0f
                }
            }

            AmbientAtmosphere.SNOW -> {
                for (i in 0 until SNOW_COUNT) {
                    snowY[i] += snowSpeed[i] * dt
                    snowX[i] += (sin(simTime * 0.9f + snowPhase[i]) * 0.028f + windTilt * 0.05f) * dt
                    if (snowY[i] > 1.05f) {
                        snowY[i] = -0.05f
                        snowX[i] = Random.nextFloat()
                    }
                    if (snowX[i] < -0.05f) snowX[i] += 1.1f
                    if (snowX[i] > 1.05f) snowX[i] -= 1.1f
                }
            }

            AmbientAtmosphere.SPRING_PETALS, AmbientAtmosphere.AUTUMN_LEAVES -> {
                for (i in 0 until FLORA_COUNT) {
                    floraY[i] += floraSpeed[i] * dt
                    floraX[i] += (sin(simTime * 1.15f + floraPhase[i]) * 0.065f + 0.045f) * dt
                    if (floraY[i] > 1.08f) {
                        floraY[i] = -0.08f
                        floraX[i] = Random.nextFloat() * 0.85f
                    }
                    if (floraX[i] > 1.08f) floraX[i] -= 1.16f
                }
            }

            AmbientAtmosphere.CLEAR_NIGHT -> {
                if (meteorProg >= 0f) {
                    meteorProg += dt * 1.45f
                    if (meteorProg >= 1f) meteorProg = -1f
                } else {
                    meteorTimer -= dt
                    if (meteorTimer <= 0f) {
                        meteorProg = 0f
                        meteorStartX = 0.25f + Random.nextFloat() * 0.65f
                        meteorStartY = 0.05f + Random.nextFloat() * 0.20f
                        meteorTimer = if (sky.isMeteorShowerPeak) {
                            4.5f + Random.nextFloat() * 5.0f
                        } else {
                            14.0f + Random.nextFloat() * 16.0f
                        }
                    }
                }
            }

            else -> Unit
        }
    }

    fun drawPhotoWithWeather(
        canvas: Canvas,
        bmp: Bitmap,
        width: Int,
        height: Int,
        alpha: Int,
        mode: AmbientAtmosphere?,
        intensityScale: Float,
        photoAccentColor: Int,
        weather: WeatherState,
        skyLuma: Float = 0.25f,
        isDeepSpacePhoto: Boolean = false,
        isPreviewMode: Boolean = false,
        moonIllumination: Float = 0.5f,
        moonAboveHorizon: Boolean = true,
        beatMid: Float = 0f,
        tiltX: Float = 0f,
        tiltY: Float = 0f
    ) {
        val bw = bmp.width.toFloat().coerceAtLeast(1f)
        val bh = bmp.height.toFloat().coerceAtLeast(1f)
        val scale = maxOf(width / bw, height / bh)
        val dw = bw * scale
        val dh = bh * scale
        val left = (width - dw) * 0.5f
        val top = (height - dh) * 0.5f

        val liveIntensity = intensityScale * (1f + beatMid.coerceIn(0f, 1f) * 0.24f)
        val isRainMode = mode == AmbientAtmosphere.DRIZZLE ||
            mode == AmbientAtmosphere.HEAVY_RAIN ||
            mode == AmbientAtmosphere.STORM

        // PASS 1: Draw 4K Photo (through AGSL Refractive Glass-Droplet Shader when raining on API 33+!)
        if (isRainMode && rainGlassShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && alpha > 16) {
            val bmpShader = getOrBuildPhotoShader(bmp, scale, left, top)
        val rainAmt = when (mode) {
                AmbientAtmosphere.DRIZZLE -> 0.52f
                AmbientAtmosphere.STORM -> 1.12f
                else -> 0.88f
            }
            val rT = Color.red(photoAccentColor) / 255f
            val gT = Color.green(photoAccentColor) / 255f
            val bT = Color.blue(photoAccentColor) / 255f

            rainGlassShader.setInputShader("photo", bmpShader)
            rainGlassShader.setFloatUniform("resolution", width.toFloat(), height.toFloat())
            rainGlassShader.setFloatUniform("time", simTime)
            rainGlassShader.setFloatUniform("rainAmount", rainAmt)
            rainGlassShader.setFloatUniform("intensity", liveIntensity)
            rainGlassShader.setFloatUniform("tintColor", rT, gT, bT, 1f)

            agslPaint.shader = rainGlassShader
            agslPaint.alpha = alpha.coerceIn(0, 255)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), agslPaint)
            agslPaint.shader = null
        } else {
            destRect.set(left, top, left + dw, top + dh)
            agslPaint.shader = null
            agslPaint.alpha = alpha.coerceIn(0, 255)
            canvas.drawBitmap(bmp, null, destRect, agslPaint)
        }

        // Compulsory Night Focus Vignette (10 PM - 6 AM): keeps dark-room unlocks comfortable (inspired by Muzei)
        // Bypassed only when user explicitly previews a daytime atmosphere in Settings.
        val isDaytimePreview = isPreviewMode && (
            mode == AmbientAtmosphere.MORNING_SUN ||
            mode == AmbientAtmosphere.GOLDEN_HOUR ||
            mode == AmbientAtmosphere.SPRING_PETALS ||
            mode == AmbientAtmosphere.AUTUMN_LEAVES ||
            mode == AmbientAtmosphere.CLOUDY ||
            mode == AmbientAtmosphere.CLEAR_AFTERNOON
        )
        // Smart Top Clock Scrim: invisible (0%) on normal/dark skies; softly feathers a top-30%
        // neutral shadow ONLY on bright white fog/snow/clouds so vibrant Lock clocks stay crisp!
        if (skyLuma > 0.56f && alpha > 10) {
            drawBrightSkyTopScrim(canvas, width, height, (alpha / 255f).coerceIn(0f, 1f), skyLuma)
        }

        refreshClockCacheIfNeeded()
        val hourNow = cachedHourNow
        if ((hourNow >= 22 || hourNow < 6) && !isDaytimePreview && alpha > 10) {
            drawCompulsoryNightFocus(canvas, width, height, (alpha / 255f).coerceIn(0f, 1f), skyLuma)
        }

        if (mode == null || alpha <= 10) return
        val alphaF = (alpha / 255f).coerceIn(0f, 1f)

        // Deep-space guard: never draw earthly clouds, sunbeams, or petals/leaves over NASA/ESA nebulas
        val suppressForDeepSpace = isDeepSpacePhoto && (
            mode == AmbientAtmosphere.MORNING_SUN ||
            mode == AmbientAtmosphere.GOLDEN_HOUR ||
            mode == AmbientAtmosphere.CLOUDY ||
            mode == AmbientAtmosphere.SPRING_PETALS ||
            mode == AmbientAtmosphere.AUTUMN_LEAVES ||
            mode == AmbientAtmosphere.CLEAR_AFTERNOON
        )

        // PASS 1B: AGSL Volumetric Fog / Sunbeams / Golden Hour / Blue Hour / Cloudy
        val agslAtmoMode = if (suppressForDeepSpace) 0f else when (mode) {
            AmbientAtmosphere.FOG -> 1f
            AmbientAtmosphere.MORNING_SUN -> 2f
            AmbientAtmosphere.GOLDEN_HOUR -> 3f
            AmbientAtmosphere.BLUE_HOUR -> 4f
            AmbientAtmosphere.CLOUDY -> 5f
            else -> 0f
        }
        val hourFloat = cachedHourFloat
        val monthNow = cachedMonthNow
        val mistySunriseBlend = mode == AmbientAtmosphere.MORNING_SUN &&
            !isPreviewMode &&
            hourFloat in 7.0f..8.5f &&
            isWinterFogConditions(weather, monthNow, hourFloat)

        if (agslAtmoMode > 0.5f && atmosphereShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val rT = Color.red(photoAccentColor) / 255f
            val gT = Color.green(photoAccentColor) / 255f
            val bT = Color.blue(photoAccentColor) / 255f

            // Misty Sunrise (7:00-8:30 AM winter fog mornings): cached lower-third gradient veil (avoids double AGSL pass!)
            if (mistySunriseBlend) {
                drawCachedLowerMistVeil(canvas, width, height, liveIntensity * alphaF * 0.55f)
            }

            val brightSkyDamp = if ((mode == AmbientAtmosphere.MORNING_SUN || mode == AmbientAtmosphere.GOLDEN_HOUR) && skyLuma > 0.72f) 0.55f else 1.0f
            atmosphereShader.setFloatUniform("resolution", width.toFloat(), height.toFloat())
            atmosphereShader.setFloatUniform("time", simTime)
            atmosphereShader.setFloatUniform("mode", agslAtmoMode)
            atmosphereShader.setFloatUniform("intensity", liveIntensity * alphaF * brightSkyDamp)
            atmosphereShader.setFloatUniform("tintColor", rT, gT, bT, 1f)
            agslPaint.shader = atmosphereShader
            agslPaint.alpha = 255
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), agslPaint)
            agslPaint.shader = null
        }

        // PASS 2: Crisp Zero-Allocation Vector Particles & Real Moon-Phase Night Wash
        when (mode) {
            AmbientAtmosphere.DRIZZLE, AmbientAtmosphere.HEAVY_RAIN, AmbientAtmosphere.STORM -> {
                drawRainStreaks(canvas, width, height, mode, liveIntensity, alphaF, photoAccentColor, weather)
                drawGlassRaindrops(canvas, width, height, liveIntensity, alphaF, photoAccentColor)
                if (mode == AmbientAtmosphere.STORM && lightningFlash > 0.02f) {
                    drawDistantLightning(canvas, width, height, lightningFlash * alphaF * liveIntensity)
                }
            }
            AmbientAtmosphere.SNOW -> drawSnowflakes(canvas, width, height, liveIntensity, alphaF, photoAccentColor)
            AmbientAtmosphere.MORNING_SUN -> {
                if (!suppressForDeepSpace) {
                    val damp = if (skyLuma > 0.72f) 0.65f else 1.0f
                    drawVolumetricSunShafts(canvas, width, height, hourFloat, 0xFFFFE6A8.toInt(), liveIntensity * damp, alphaF)
                    drawSunlitMotes(canvas, width, height, liveIntensity * damp, alphaF, photoAccentColor, 0xFFFFF4D6.toInt())
                }
            }
            AmbientAtmosphere.GOLDEN_HOUR -> {
                if (!suppressForDeepSpace) {
                    val damp = if (skyLuma > 0.72f) 0.60f else 0.85f
                    drawVolumetricSunShafts(canvas, width, height, hourFloat, 0xFFFFB86B.toInt(), liveIntensity * damp, alphaF)
                    drawSunlitMotes(canvas, width, height, liveIntensity * damp, alphaF, photoAccentColor, 0xFFFFD08A.toInt())
                }
            }
            AmbientAtmosphere.CLEAR_AFTERNOON -> {
                if (!suppressForDeepSpace) {
                    drawVolumetricSunShafts(canvas, width, height, hourFloat, 0xFFFFF4DC.toInt(), liveIntensity * 0.55f, alphaF)
                    drawSunlitMotes(canvas, width, height, liveIntensity * 0.52f, alphaF, photoAccentColor, 0xFFFFFBF0.toInt())
                }
            }
            AmbientAtmosphere.BLUE_HOUR -> {
                // Early twilight stars (first 7 faint stars in upper sky when sky isn't bright)
                if (skyLuma <= 0.42f && !isDeepSpacePhoto) {
                    drawStarlight(canvas, width, height, liveIntensity * 0.48f, alphaF, photoAccentColor, maxStars = 7, allowMeteor = false)
                }
            }
            AmbientAtmosphere.CLEAR_NIGHT -> {
                // Real Moon-Phase Moonlight Edge Wash + Atmospheric Moon Halo
                if (!isDeepSpacePhoto && moonAboveHorizon && moonIllumination > 0.25f) {
                    drawMoonlightWash(canvas, width, height, moonIllumination, liveIntensity, alphaF)
                    drawMoonAtmosphericHalo(canvas, width, height, moonIllumination, liveIntensity, alphaF)
                }
                // Smart Sky-Aware Star Guard: NEVER draw stars over bright daytime skies!
                if (skyLuma <= 0.34f) {
                    val spaceScale = if (isDeepSpacePhoto) 0.45f else (1.08f - moonIllumination * 0.24f)
                    drawStarlight(canvas, width, height, liveIntensity * spaceScale, alphaF, photoAccentColor)
                }
            }
            AmbientAtmosphere.SPRING_PETALS -> {
                if (!suppressForDeepSpace) drawFlora(canvas, width, height, true, liveIntensity, alphaF, photoAccentColor)
            }
            AmbientAtmosphere.AUTUMN_LEAVES -> {
                if (!suppressForDeepSpace) drawFlora(canvas, width, height, false, liveIntensity, alphaF, photoAccentColor)
            }
            else -> Unit
        }

        // PASS 3 (BeatWall v27.1): Subtle Film-Grade Time-of-Day Tint + 3-Layer Gyro Foreground Depth Bokeh (overdraw-guarded)
        if (!suppressForDeepSpace && alphaF > 0.08f && liveIntensity >= 0.20f) {
            drawFilmTimeOfDayGrade(canvas, width, height, hourFloat, alphaF)
            drawForegroundDepthBokeh(canvas, width, height, mode, photoAccentColor, liveIntensity, alphaF, tiltX, tiltY)
        }
    }

    private fun drawVolumetricSunShafts(
        canvas: Canvas, width: Int, height: Int, hourFloat: Float, tint: Int, strength: Float, alphaF: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val fromLeft = hourFloat >= 13.5f
        val baseAlpha = (24f * strength * alphaF).toInt().coerceIn(0, 32)
        if (baseAlpha <= 1) return
        fxAtmoPaint.xfermode = fxScreenXfer
        for (i in 0 until 3) {
            val sway = sin((simTime * 0.22 + i * 1.4).toDouble()).toFloat() * w * 0.035f
            val topX = if (fromLeft) w * (0.04f + i * 0.17f) + sway else w * (0.96f - i * 0.17f) + sway
            val botX = if (fromLeft) topX + w * 0.42f else topX - w * 0.42f
            val halfTop = w * (0.045f + i * 0.015f)
            val halfBot = halfTop * 2.1f
            fxAtmoPaint.color = (tint and 0x00FFFFFF) or (((baseAlpha * (1f - i * 0.18f)).toInt().coerceIn(1, 32)) shl 24)
            godRayPath.reset()
            godRayPath.moveTo(topX - halfTop, 0f)
            godRayPath.lineTo(topX + halfTop, 0f)
            godRayPath.lineTo(botX + halfBot, h * 0.78f)
            godRayPath.lineTo(botX - halfBot, h * 0.78f)
            godRayPath.close()
            canvas.drawPath(godRayPath, fxAtmoPaint)
        }
        fxAtmoPaint.xfermode = null
    }

    private fun drawGlassRaindrops(
        canvas: Canvas, width: Int, height: Int, strength: Float, alphaF: Float, accent: Int
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val baseA = (128f * strength * alphaF).toInt().coerceIn(0, 145)
        if (baseA <= 3) return
        val tint = ColorUtils.blendARGB(accent, Color.WHITE, 0.65f)
        for (i in 0 until glassDropCount) {
            val yNorm = (gdY[i] + simTime * gdSpeed[i]) % 1.08f
            val x = w * gdX[i] + sin((simTime * 0.7 + i * 1.9).toDouble()).toFloat() * 3.5f
            val y = h * (yNorm - 0.04f)
            if (y < -20f || y > h + 20f) continue
            val r = gdRadius[i] * (width / 1080f).coerceIn(0.8f, 1.4f)
            // Faint wet trail above sliding glass bead
            fxAtmoPaint.color = (tint and 0x00FFFFFF) or (((baseA * 0.22f).toInt().coerceIn(1, 36)) shl 24)
            canvas.drawOval(x - r * 0.42f, y - r * 5.2f, x + r * 0.42f, y, fxAtmoPaint)
            // Translucent glass droplet body
            fxAtmoPaint.color = (tint and 0x00FFFFFF) or (((baseA * 0.48f).toInt().coerceIn(2, 76)) shl 24)
            canvas.drawOval(x - r, y - r * 1.25f, x + r, y + r * 1.25f, fxAtmoPaint)
            // Crisp specular top-left light catch
            fxAtmoPaint.color = Color.argb((baseA * 0.85f).toInt().coerceIn(4, 165), 255, 255, 255)
            canvas.drawCircle(x - r * 0.28f, y - r * 0.35f, r * 0.32f, fxAtmoPaint)
        }
    }

    private fun drawMoonAtmosphericHalo(
        canvas: Canvas, width: Int, height: Int, moonIllum: Float, strength: Float, alphaF: Float
    ) {
        val cx = width * 0.78f
        val cy = height * 0.19f
        val r = width * (0.16f + 0.08f * moonIllum)
        val a = (24f * moonIllum * strength * alphaF).toInt().coerceIn(0, 28)
        if (a <= 1) return
        fxAtmoPaint.xfermode = fxScreenXfer
        fxAtmoPaint.color = Color.argb(a, 186, 214, 255)
        canvas.drawCircle(cx, cy, r, fxAtmoPaint)
        fxAtmoPaint.color = Color.argb((a * 0.75f).toInt(), 235, 244, 255)
        canvas.drawCircle(cx, cy, r * 0.45f, fxAtmoPaint)
        fxAtmoPaint.xfermode = null
    }

    private fun drawFilmTimeOfDayGrade(
        canvas: Canvas, width: Int, height: Int, hourFloat: Float, alphaF: Float
    ) {
        val gradeCol = when {
            hourFloat in 5.5f..8.2f -> Color.argb((16f * alphaF).toInt().coerceIn(0, 18), 255, 198, 120)
            hourFloat in 16.5f..18.75f -> Color.argb((18f * alphaF).toInt().coerceIn(0, 20), 255, 166, 98)
            hourFloat >= 20.0f || hourFloat < 5.0f -> Color.argb((16f * alphaF).toInt().coerceIn(0, 18), 24, 32, 72)
            else -> 0
        }
        if (gradeCol != 0) {
            fxAtmoPaint.color = gradeCol
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fxAtmoPaint)
        }
    }

    private fun drawForegroundDepthBokeh(
        canvas: Canvas, width: Int, height: Int, mode: AmbientAtmosphere,
        accent: Int, strength: Float, alphaF: Float, tiltX: Float, tiltY: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val shiftX = tiltX * w * 0.042f
        val shiftY = tiltY * h * 0.026f
        val tint = when (mode) {
            AmbientAtmosphere.MORNING_SUN, AmbientAtmosphere.GOLDEN_HOUR -> ColorUtils.blendARGB(0xFFFFD89B.toInt(), accent, 0.30f)
            AmbientAtmosphere.CLEAR_NIGHT, AmbientAtmosphere.BLUE_HOUR -> ColorUtils.blendARGB(0xFFA5C8FF.toInt(), accent, 0.35f)
            else -> ColorUtils.blendARGB(Color.WHITE, accent, 0.45f)
        }
        fxAtmoPaint.xfermode = fxScreenXfer
        for (i in 0 until depthBokehCount) {
            val ph = dbPhase[i]
            val bx = (w * dbX[i] + shiftX + sin((simTime * 0.28 + ph).toDouble()).toFloat() * w * 0.022f).coerceIn(-w * 0.05f, w * 1.05f)
            val by = (h * dbY[i] + shiftY + cos((simTime * 0.22 + ph).toDouble()).toFloat() * h * 0.018f).coerceIn(-h * 0.05f, h * 1.05f)
            val r = w * dbSize[i]
            val pulse = 0.55f + 0.45f * sin((simTime * 0.9 + ph).toDouble()).toFloat()
            val a = (20f * strength * alphaF * pulse).toInt().coerceIn(0, 26)
            if (a <= 1) continue
            fxAtmoPaint.color = (tint and 0x00FFFFFF) or (a shl 24)
            canvas.drawCircle(bx, by, r, fxAtmoPaint)
        }
        fxAtmoPaint.xfermode = null
    }

    private fun isWinterFogConditions(weather: WeatherState, month: Int, hour: Float): Boolean {
        val isWinter = month == Calendar.NOVEMBER || month == Calendar.DECEMBER ||
            month == Calendar.JANUARY || month == Calendar.FEBRUARY
        if (!isWinter || hour !in 5.0f..8.5f) return false
        return weather.wmoCode in 45..48 ||
            weather.visibilityM < 3500f ||
            (weather.tempC <= 19.5f && weather.humidityPct >= 75)
    }

    private fun drawCachedLowerMistVeil(canvas: Canvas, width: Int, height: Int, strength: Float) {
        val qA = (((strength.coerceIn(0f, 1f) * 92f).toInt() + 2) / 4) * 4
        if (qA <= 2) return
        if (cachedMistShader == null || cachedMistW != width || cachedMistH != height || cachedMistAlpha != qA) {
            cachedMistW = width
            cachedMistH = height
            cachedMistAlpha = qA
            cachedMistShader = LinearGradient(
                0f, height * 0.48f, 0f, height.toFloat(),
                intArrayOf(Color.TRANSPARENT, Color.argb((qA * 0.45f).toInt(), 218, 232, 246), Color.argb(qA, 224, 236, 248)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        flashPaint.shader = cachedMistShader
        flashPaint.alpha = 255
        canvas.drawRect(0f, height * 0.48f, width.toFloat(), height.toFloat(), flashPaint)
        flashPaint.shader = null
    }

    private fun drawMoonlightWash(
        canvas: Canvas,
        width: Int,
        height: Int,
        moonIllum: Float,
        intensity: Float,
        alphaF: Float
    ) {
        val strength = ((moonIllum - 0.35f) / 0.65f).coerceIn(0f, 1f)
        val peakA = (strength * 54f * intensity * alphaF).toInt().coerceIn(0, 76)
        val qA = ((peakA + 2) / 4) * 4
        if (qA <= 2) return
        if (cachedMoonShader == null || cachedMoonW != width || cachedMoonH != height || cachedMoonAlpha != qA) {
            cachedMoonW = width
            cachedMoonH = height
            cachedMoonAlpha = qA
            val rad = maxOf(width, height) * 0.68f
            cachedMoonShader = android.graphics.RadialGradient(
                width * 0.16f, height * 0.08f, rad,
                intArrayOf(Color.argb(qA, 192, 218, 255), Color.argb(qA / 3, 140, 178, 240), Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        flashPaint.shader = cachedMoonShader
        flashPaint.alpha = 255
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), flashPaint)
        flashPaint.shader = null
    }

    private fun drawBrightSkyTopScrim(canvas: Canvas, width: Int, height: Int, alphaF: Float, skyLuma: Float) {
        val t = ((skyLuma - 0.56f) / 0.30f).coerceIn(0f, 1f)
        val topAlpha = (t * 102f * alphaF).toInt().coerceIn(0, 108)
        val qA = ((topAlpha + 2) / 4) * 4
        if (qA <= 2) return
        val scrimH = height * 0.32f
        if (cachedTopScrimShader == null || cachedTopScrimW != width || cachedTopScrimH != height || cachedTopScrimAlpha != qA) {
            cachedTopScrimW = width
            cachedTopScrimH = height
            cachedTopScrimAlpha = qA
            cachedTopScrimShader = LinearGradient(
                0f, 0f, 0f, scrimH,
                intArrayOf(
                    Color.argb(qA, 8, 12, 20),
                    Color.argb((qA * 0.52f).toInt(), 8, 12, 20),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        flashPaint.shader = cachedTopScrimShader
        flashPaint.alpha = 255
        canvas.drawRect(0f, 0f, width.toFloat(), scrimH, flashPaint)
        flashPaint.shader = null
    }

    private fun drawCompulsoryNightFocus(canvas: Canvas, width: Int, height: Int, alphaF: Float, skyLuma: Float) {
        if (nightVigShader == null || lastVigW != width || lastVigH != height) {
            lastVigW = width
            lastVigH = height
            val rad = maxOf(width, height) * 0.72f
            nightVigShader = android.graphics.RadialGradient(
                width * 0.5f, height * 0.46f, rad,
                intArrayOf(0x00000000, 0x3804060D, 0x8202040A.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val extraDim = if (skyLuma > 0.45f) 1.25f else 1.0f
        nightVignettePaint.shader = nightVigShader
        nightVignettePaint.alpha = (210f * alphaF * extraDim).toInt().coerceIn(0, 245)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), nightVignettePaint)
    }

    private fun getOrBuildPhotoShader(bmp: Bitmap, scale: Float, left: Float, top: Float): BitmapShader {
        val existing = cachedPhotoShader
        val shader = if (cachedPhotoRef === bmp && existing != null) {
            existing
        } else {
            BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                cachedPhotoRef = bmp
                cachedPhotoShader = it
            }
        }
        shaderMatrix.reset()
        shaderMatrix.setScale(scale, scale)
        shaderMatrix.postTranslate(left, top)
        shader.setLocalMatrix(shaderMatrix)
        return shader
    }

    private fun tintWithPhoto(baseColor: Int, photoAccent: Int, ratio: Float = 0.20f): Int {
        val r = (Color.red(baseColor) * (1f - ratio) + Color.red(photoAccent) * ratio).toInt().coerceIn(0, 255)
        val g = (Color.green(baseColor) * (1f - ratio) + Color.green(photoAccent) * ratio).toInt().coerceIn(0, 255)
        val b = (Color.blue(baseColor) * (1f - ratio) + Color.blue(photoAccent) * ratio).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun drawRainStreaks(
        canvas: Canvas,
        width: Int,
        height: Int,
        mode: AmbientAtmosphere,
        intensity: Float,
        alphaF: Float,
        photoAccent: Int,
        weather: WeatherState
    ) {
        val count = when (mode) {
            AmbientAtmosphere.DRIZZLE -> (RAIN_COUNT * 0.45f).toInt()
            AmbientAtmosphere.STORM -> RAIN_COUNT
            else -> (RAIN_COUNT * 0.78f).toInt()
        }
        val windTilt = (0.12f + (weather.windKmh / 55f).coerceIn(0f, 0.22f)) *
            (if (weather.windDirDeg in 0f..180f) 1f else -1f)
        val col = tintWithPhoto(0xFFDCEEFF.toInt(), photoAccent, 0.22f)
        streakPaint.color = col

        for (i in 0 until count) {
            val d = rainDepth[i]
            val x1 = rainX[i] * width
            val y1 = rainY[i] * height
            val lenPx = rainLen[i] * height * (0.85f + 0.25f * intensity)
            val dx = lenPx * windTilt
            streakPaint.strokeWidth = 1.1f + d * 1.9f
            val a = ((38f + d * 88f) * intensity * alphaF).toInt().coerceIn(0, 170)
            streakPaint.alpha = a
            canvas.drawLine(x1, y1, x1 + dx, y1 + lenPx, streakPaint)
        }
    }

    private fun drawDistantLightning(canvas: Canvas, width: Int, height: Int, strength: Float) {
        val pulse = if (strength > 0.55f) strength else strength * (0.4f + 0.6f * abs(sin(simTime * 28f)))
        val a = (pulse * 125f).toInt().coerceIn(0, 145)
        if (a <= 2) return
        if (cachedFlashShader == null || cachedFlashH != height) {
            cachedFlashH = height
            cachedFlashShader = LinearGradient(
                0f, 0f, 0f, height * 0.48f,
                Color.rgb(224, 236, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
        }
        flashPaint.shader = cachedFlashShader
        flashPaint.alpha = a
        canvas.drawRect(0f, 0f, width.toFloat(), height * 0.48f, flashPaint)
        flashPaint.shader = null
    }

    private fun drawSnowflakes(
        canvas: Canvas,
        width: Int,
        height: Int,
        intensity: Float,
        alphaF: Float,
        photoAccent: Int
    ) {
        val count = (SNOW_COUNT * (0.65f + 0.35f * intensity)).toInt().coerceAtMost(SNOW_COUNT)
        val col = tintWithPhoto(0xFFF4F8FF.toInt(), photoAccent, 0.16f)
        particlePaint.color = col
        for (i in 0 until count) {
            val cx = snowX[i] * width
            val cy = snowY[i] * height
            val r = snowR[i] * (0.85f + 0.2f * intensity)
            val depthAlpha = if (r > 5.5f) 0.52f else 0.80f
            val a = (depthAlpha * 210f * alphaF * intensity.coerceAtMost(1.25f)).toInt().coerceIn(0, 225)
            particlePaint.alpha = a
            canvas.drawCircle(cx, cy, r, particlePaint)
        }
    }

    private fun drawSunlitMotes(
        canvas: Canvas,
        width: Int,
        height: Int,
        intensity: Float,
        alphaF: Float,
        photoAccent: Int,
        baseColor: Int = 0xFFFFF4D6.toInt()
    ) {
        val col = tintWithPhoto(baseColor, photoAccent, 0.18f)
        particlePaint.color = col
        for (i in 0 until MOTE_COUNT) {
            val ph = motePhase[i]
            val cx = (moteX[i] + sin(simTime * 0.28f + ph) * 0.035f) * width
            val cy = (moteY[i] + cos(simTime * 0.22f + ph) * 0.025f) * height
            val twinkle = 0.35f + 0.65f * (0.5f + 0.5f * sin(simTime * 1.1f + ph))
            particlePaint.alpha = (twinkle * 115f * intensity * alphaF).toInt().coerceIn(0, 165)
            canvas.drawCircle(cx, cy, moteR[i], particlePaint)
        }
    }

    private fun drawStarlight(
        canvas: Canvas,
        width: Int,
        height: Int,
        intensity: Float,
        alphaF: Float,
        photoAccent: Int,
        maxStars: Int = STAR_COUNT,
        allowMeteor: Boolean = true
    ) {
        val col = tintWithPhoto(0xFFEAF4FF.toInt(), photoAccent, 0.18f)
        particlePaint.color = col
        val count = maxStars.coerceIn(1, STAR_COUNT)
        for (i in 0 until count) {
            val tw = 0.22f + 0.78f * (0.5f + 0.5f * sin(simTime * (1.2f + (i % 5) * 0.25f) + starPhase[i]))
            particlePaint.alpha = (tw * 185f * intensity * alphaF).toInt().coerceIn(0, 220)
            canvas.drawCircle(starX[i] * width, starY[i] * height, starR[i], particlePaint)
        }
        if (allowMeteor && meteorProg in 0f..1f) {
            val p = meteorProg
            val x = (meteorStartX - p * 0.36f) * width
            val y = (meteorStartY + p * 0.18f) * height
            val tailLen = width * 0.13f * sin(p * PI.toFloat())
            streakPaint.color = col
            streakPaint.strokeWidth = 2.6f
            streakPaint.alpha = (sin(p * PI.toFloat()) * 215f * alphaF).toInt().coerceIn(0, 230)
            canvas.drawLine(x, y, x + tailLen, y - tailLen * 0.5f, streakPaint)
        }
    }

    private fun drawFlora(
        canvas: Canvas,
        width: Int,
        height: Int,
        isSpringPetals: Boolean,
        intensity: Float,
        alphaF: Float,
        photoAccent: Int
    ) {
        // Uses hoisted pre-allocated springPalette / autumnPalette (zero per-frame array allocation)
        val pal = if (isSpringPetals) springPalette else autumnPalette
        val count = (FLORA_COUNT * (0.65f + 0.35f * intensity)).toInt().coerceAtMost(FLORA_COUNT)

        for (i in 0 until count) {
            val cx = floraX[i] * width
            val cy = floraY[i] * height
            val sz = floraSize[i] * (0.9f + 0.18f * intensity)
            val rot = (simTime * 42f + floraPhase[i] * 57f) % 360f
            val tumble = 0.45f + 0.55f * abs(cos(simTime * 1.6f + floraPhase[i]))

            particlePaint.color = tintWithPhoto(pal[floraHueIdx[i] % pal.size], photoAccent, 0.16f)
            particlePaint.alpha = (185f * alphaF * intensity.coerceAtMost(1.25f)).toInt().coerceIn(0, 225)

            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(rot)
            canvas.scale(1f, tumble)
            floraPath.reset()
            if (isSpringPetals) {
                floraPath.moveTo(0f, -sz)
                floraPath.cubicTo(sz * 0.85f, -sz * 0.35f, sz * 0.65f, sz * 0.75f, 0f, sz * 0.9f)
                floraPath.cubicTo(-sz * 0.65f, sz * 0.75f, -sz * 0.85f, -sz * 0.35f, 0f, -sz)
            } else {
                floraPath.moveTo(0f, -sz * 1.2f)
                floraPath.cubicTo(sz * 0.95f, -sz * 0.25f, sz * 0.70f, sz * 0.65f, 0f, sz * 1.15f)
                floraPath.cubicTo(-sz * 0.70f, sz * 0.65f, -sz * 0.95f, -sz * 0.25f, 0f, -sz * 1.2f)
            }
            floraPath.close()
            canvas.drawPath(floraPath, particlePaint)
            canvas.restore()
        }
    }
}
