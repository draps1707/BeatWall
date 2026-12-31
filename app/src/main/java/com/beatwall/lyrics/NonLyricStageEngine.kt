package com.beatwall.lyrics

import android.graphics.Canvas
import com.beatwall.lyrics.spotify.MoodPreset
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * BeatWall v27.0 — 14-World Generative Non-Lyrics Audio-Art Showcase
 *
 * Strictly zero per-frame allocations, zero boxes/cards, zero circular rings,
 * zero spiky rays, and zero bar-graph equalizers. Pure OLED generative light art.
 */
class NonLyricStageEngine {

    private val recentStages = ArrayDeque<NonLyricStageStyle>()
    private var lastTrackKey: String? = null
    private var currentStage: NonLyricStageStyle = NonLyricStageStyle.KINETIC_PRISM_BEAMS

    private val screenXfer = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val workPath = Path()
    private val beamColorsBuf = IntArray(4)

    // Pre-allocated particle & node pools (zero GC churn)
    private val starCount = 64
    private val starAngle = FloatArray(starCount)
    private val starRadius = FloatArray(starCount)
    private val starSpeed = FloatArray(starCount)
    private val starSize = FloatArray(starCount)

    private val fireflyCount = 34
    private val ffX = FloatArray(fireflyCount)
    private val ffY = FloatArray(fireflyCount)
    private val ffPhase = FloatArray(fireflyCount)
    private val ffDepth = FloatArray(fireflyCount)
    private val ffWarm = BooleanArray(fireflyCount)

    private val fieldCount = 38
    private val fieldSeedX = FloatArray(fieldCount)
    private val fieldSeedY = FloatArray(fieldCount)
    private val fieldPhase = FloatArray(fieldCount)

    // v27.0 pools: Constellation Mesh, Floating Sky Lanterns, City Night Bokeh
    private val meshCount = 26
    private val meshBaseX = FloatArray(meshCount)
    private val meshBaseY = FloatArray(meshCount)
    private val meshPhase = FloatArray(meshCount)
    private val meshCurX = FloatArray(meshCount)
    private val meshCurY = FloatArray(meshCount)

    private val lanternCount = 16
    private val lanX = FloatArray(lanternCount)
    private val lanY0 = FloatArray(lanternCount)
    private val lanSpeed = FloatArray(lanternCount)
    private val lanScale = FloatArray(lanternCount)
    private val lanPhase = FloatArray(lanternCount)

    private val bokehCount = 22
    private val bokX = FloatArray(bokehCount)
    private val bokY = FloatArray(bokehCount)
    private val bokR = FloatArray(bokehCount)
    private val bokPhase = FloatArray(bokehCount)
    private val bokTone = IntArray(bokehCount)

    init {
        val rng = Random(27001)
        for (i in 0 until starCount) {
            starAngle[i] = rng.nextFloat() * (PI.toFloat() * 2f)
            starRadius[i] = 0.06f + rng.nextFloat() * 0.94f
            starSpeed[i] = 0.035f + rng.nextFloat() * 0.085f
            starSize[i] = 0.8f + rng.nextFloat() * 1.9f
        }
        for (i in 0 until fireflyCount) {
            ffX[i] = 0.08f + rng.nextFloat() * 0.84f
            ffY[i] = 0.24f + rng.nextFloat() * 0.56f
            ffPhase[i] = rng.nextFloat() * 6.283f
            ffDepth[i] = 0.35f + rng.nextFloat() * 0.65f
            ffWarm[i] = (i % 3 != 0)
        }
        for (i in 0 until fieldCount) {
            fieldSeedX[i] = 0.05f + (i.toFloat() / fieldCount.toFloat()) * 0.90f
            fieldSeedY[i] = 0.28f + rng.nextFloat() * 0.46f
            fieldPhase[i] = rng.nextFloat() * 6.283f
        }
        for (i in 0 until meshCount) {
            meshBaseX[i] = 0.08f + rng.nextFloat() * 0.84f
            meshBaseY[i] = 0.22f + rng.nextFloat() * 0.56f
            meshPhase[i] = rng.nextFloat() * 6.283f
        }
        for (i in 0 until lanternCount) {
            lanX[i] = 0.08f + rng.nextFloat() * 0.84f
            lanY0[i] = rng.nextFloat()
            lanSpeed[i] = 0.016f + rng.nextFloat() * 0.022f
            lanScale[i] = 0.55f + rng.nextFloat() * 0.85f
            lanPhase[i] = rng.nextFloat() * 6.283f
        }
        for (i in 0 until bokehCount) {
            bokX[i] = 0.05f + rng.nextFloat() * 0.90f
            bokY[i] = 0.16f + rng.nextFloat() * 0.68f
            bokR[i] = 0.032f + rng.nextFloat() * 0.072f
            bokPhase[i] = rng.nextFloat() * 6.283f
            bokTone[i] = i % 4
        }
    }

    fun resetSelectionCache() {
        lastTrackKey = null
    }

    fun resolveStageForTrack(
        trackKey: String,
        pref: NonLyricStageStyle,
        isSacred: Boolean,
        moodPreset: MoodPreset? = null,
        artistGenres: Set<String> = emptySet()
    ): NonLyricStageStyle {
        if (pref != NonLyricStageStyle.AUTO_ROTATE) {
            currentStage = pref
            return pref
        }
        if (trackKey == lastTrackKey) {
            return currentStage
        }
        val genreJoined = if (artistGenres.isNotEmpty()) artistGenres.joinToString(" ").lowercase() else ""
        val picked = if (isSacred || moodPreset == MoodPreset.SACRED || moodPreset == MoodPreset.SHAKTI_TANDAV || moodPreset == MoodPreset.VEDIC_MANTRAS) {
            val sacredPool = if (moodPreset == MoodPreset.SHAKTI_TANDAV || moodPreset == MoodPreset.VEDIC_MANTRAS) {
                listOf(NonLyricStageStyle.GOLDEN_LOTUS_BREATH, NonLyricStageStyle.FLOATING_LANTERNS, NonLyricStageStyle.DEEP_SPACE_NEBULA)
            } else {
                listOf(NonLyricStageStyle.GOLDEN_LOTUS_BREATH, NonLyricStageStyle.FLOATING_LANTERNS)
            }
            sacredPool[(trackKey.hashCode() and 0x7FFFFFFF) % sacredPool.size]
        } else {
            val poolAll = when {
                moodPreset == MoodPreset.SOOTHING || genreJoined.contains("sleep") || genreJoined.contains("ambient") || genreJoined.contains("nature") -> listOf(
                    NonLyricStageStyle.LIQUID_CAUSTICS,
                    NonLyricStageStyle.BIOLUMINESCENT_FIREFLIES,
                    NonLyricStageStyle.DEEP_SPACE_NEBULA,
                    NonLyricStageStyle.HORIZONTAL_AURORA_SILK,
                    NonLyricStageStyle.INK_WATER_PLUMES,
                    NonLyricStageStyle.TOPOGRAPHIC_WAVES
                )
                moodPreset == MoodPreset.CLASSICAL || genreJoined.contains("classical") || genreJoined.contains("hindustani") || genreJoined.contains("carnatic") -> listOf(
                    NonLyricStageStyle.GOLDEN_LOTUS_BREATH,
                    NonLyricStageStyle.ACOUSTIC_SILK_RIBBONS,
                    NonLyricStageStyle.HARMONIC_LISSAJOUS,
                    NonLyricStageStyle.INK_WATER_PLUMES
                )
                moodPreset == MoodPreset.DJ_EDM || moodPreset == MoodPreset.MASHUPS || moodPreset == MoodPreset.ENERGETIC ||
                    genreJoined.contains("edm") || genreJoined.contains("electronic") || genreJoined.contains("hip hop") -> listOf(
                    NonLyricStageStyle.KINETIC_PRISM_BEAMS,
                    NonLyricStageStyle.MAGNETIC_FLOW_FIELD,
                    NonLyricStageStyle.CONSTELLATION_MESH,
                    NonLyricStageStyle.CITY_NIGHT_BOKEH
                )
                moodPreset == MoodPreset.MONSOON_DRIVE -> listOf(
                    NonLyricStageStyle.LIQUID_CAUSTICS,
                    NonLyricStageStyle.CITY_NIGHT_BOKEH,
                    NonLyricStageStyle.HORIZONTAL_AURORA_SILK,
                    NonLyricStageStyle.TOPOGRAPHIC_WAVES
                )
                moodPreset == MoodPreset.UNPLUGGED || moodPreset == MoodPreset.HINDI || moodPreset == MoodPreset.GOLD_2000S -> listOf(
                    NonLyricStageStyle.ACOUSTIC_SILK_RIBBONS,
                    NonLyricStageStyle.BIOLUMINESCENT_FIREFLIES,
                    NonLyricStageStyle.FLOATING_LANTERNS,
                    NonLyricStageStyle.CITY_NIGHT_BOKEH,
                    NonLyricStageStyle.INK_WATER_PLUMES
                )
                else -> listOf(
                    NonLyricStageStyle.KINETIC_PRISM_BEAMS,
                    NonLyricStageStyle.LIQUID_CAUSTICS,
                    NonLyricStageStyle.HARMONIC_LISSAJOUS,
                    NonLyricStageStyle.MAGNETIC_FLOW_FIELD,
                    NonLyricStageStyle.BIOLUMINESCENT_FIREFLIES,
                    NonLyricStageStyle.DEEP_SPACE_NEBULA,
                    NonLyricStageStyle.GOLDEN_LOTUS_BREATH,
                    NonLyricStageStyle.ACOUSTIC_SILK_RIBBONS,
                    NonLyricStageStyle.CONSTELLATION_MESH,
                    NonLyricStageStyle.FLOATING_LANTERNS,
                    NonLyricStageStyle.TOPOGRAPHIC_WAVES,
                    NonLyricStageStyle.HORIZONTAL_AURORA_SILK,
                    NonLyricStageStyle.CITY_NIGHT_BOKEH,
                    NonLyricStageStyle.INK_WATER_PLUMES
                )
            }
            val fresh = poolAll.filter { it !in recentStages }
            val candidates = if (fresh.isNotEmpty()) fresh else poolAll
            val h = (trackKey.hashCode() and 0x7FFFFFFF)
            candidates[(h + recentStages.size) % candidates.size]
        }
        lastTrackKey = trackKey
        currentStage = picked
        recentStages.addLast(picked)
        while (recentStages.size > 5) {
            recentStages.removeFirst()
        }
        return picked
    }

    /**
     * Draws the active non-lyrics audio-art world.
     * Returns true if this engine rendered a custom centerpiece world,
     * or false if ACOUSTIC_SILK_RIBBONS should take center stage.
     */
    fun drawStage(
        canvas: Canvas,
        width: Int,
        height: Int,
        centerY: Float,
        style: NonLyricStageStyle,
        primary: Int,
        vibrant: Int,
        brightTip: Int,
        timeSec: Double,
        bass: Float,
        mid: Float,
        treble: Float,
        beatHit: Float,
        masterAlpha: Int,
        density: Float
    ): Boolean {
        if (masterAlpha <= 3 || style == NonLyricStageStyle.ACOUSTIC_SILK_RIBBONS || style == NonLyricStageStyle.AUTO_ROTATE) {
            return false
        }
        when (style) {
            NonLyricStageStyle.KINETIC_PRISM_BEAMS ->
                drawKineticPrismBeams(canvas, width, height, primary, vibrant, brightTip, timeSec, bass, treble, masterAlpha, density)
            NonLyricStageStyle.LIQUID_CAUSTICS ->
                drawLiquidCaustics(canvas, width, height, centerY, primary, vibrant, brightTip, timeSec, bass, treble, masterAlpha, density)
            NonLyricStageStyle.HARMONIC_LISSAJOUS ->
                drawHarmonicLissajous(canvas, width, height, centerY, primary, vibrant, brightTip, timeSec, bass, mid, masterAlpha, density)
            NonLyricStageStyle.MAGNETIC_FLOW_FIELD ->
                drawMagneticFlowField(canvas, width, height, centerY, primary, vibrant, brightTip, timeSec, bass, beatHit, masterAlpha, density)
            NonLyricStageStyle.BIOLUMINESCENT_FIREFLIES ->
                drawBioluminescentFireflies(canvas, width, height, vibrant, brightTip, timeSec, mid, treble, masterAlpha, density)
            NonLyricStageStyle.DEEP_SPACE_NEBULA ->
                drawDeepSpaceNebula(canvas, width, height, centerY, primary, vibrant, brightTip, timeSec, bass, beatHit, masterAlpha, density)
            NonLyricStageStyle.GOLDEN_LOTUS_BREATH ->
                drawGoldenLotusBreath(canvas, width, height, centerY, vibrant, brightTip, timeSec, bass, mid, masterAlpha, density)
            NonLyricStageStyle.CONSTELLATION_MESH ->
                drawConstellationMesh(canvas, width, height, primary, vibrant, brightTip, timeSec, treble, beatHit, masterAlpha, density)
            NonLyricStageStyle.FLOATING_LANTERNS ->
                drawFloatingLanterns(canvas, width, height, vibrant, brightTip, timeSec, mid, masterAlpha, density)
            NonLyricStageStyle.TOPOGRAPHIC_WAVES ->
                drawTopographicWaves(canvas, width, height, centerY, primary, vibrant, brightTip, timeSec, bass, mid, masterAlpha, density)
            NonLyricStageStyle.HORIZONTAL_AURORA_SILK ->
                drawHorizontalAuroraSilk(canvas, width, height, centerY, primary, vibrant, brightTip, timeSec, bass, treble, masterAlpha, density)
            NonLyricStageStyle.CITY_NIGHT_BOKEH ->
                drawCityNightBokeh(canvas, width, height, primary, vibrant, brightTip, timeSec, bass, mid, masterAlpha, density)
            NonLyricStageStyle.INK_WATER_PLUMES ->
                drawInkWaterPlumes(canvas, width, height, primary, vibrant, brightTip, timeSec, bass, mid, masterAlpha, density)
            else -> return false
        }
        return true
    }

    // 1. Kinetic Prism Stage Beams
    private fun drawKineticPrismBeams(
        canvas: Canvas, width: Int, height: Int,
        primary: Int, vibrant: Int, brightTip: Int,
        timeSec: Double, bass: Float, treble: Float, masterAlpha: Int, density: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        beamPaint.xfermode = screenXfer
        beamColorsBuf[0] = vibrant; beamColorsBuf[1] = primary; beamColorsBuf[2] = brightTip; beamColorsBuf[3] = vibrant
        for (b in 0 until 4) {
            val phase = timeSec * (0.16 + b * 0.04) + b * 1.55
            val topX = w * (0.12f + b * 0.24f + sin(phase).toFloat() * 0.14f)
            val botX = topX + w * (0.28f * (if (b % 2 == 0) 1f else -1f)) + cos(phase * 0.8).toFloat() * w * 0.08f
            val halfW = w * (0.065f + 0.025f * bass + (b % 2) * 0.02f)
            val alpha = (masterAlpha * (0.085f + 0.055f * bass)).toInt().coerceIn(0, 42)
            if (alpha <= 1) continue
            beamPaint.color = (beamColorsBuf[b] and 0x00FFFFFF) or (alpha shl 24)
            workPath.reset()
            workPath.moveTo(topX - halfW * 0.65f, 0f)
            workPath.lineTo(topX + halfW * 0.65f, 0f)
            workPath.lineTo(botX + halfW * 1.45f, h)
            workPath.lineTo(botX - halfW * 1.45f, h)
            workPath.close()
            canvas.drawPath(workPath, beamPaint)
        }
        beamPaint.xfermode = null

        for (i in 0 until 24) {
            val mx = w * ((ffX[i] + (timeSec * 0.012 * (if (i % 2 == 0) 1.0 else -1.0)).toFloat() + 10f) % 1f)
            val my = h * ((ffY[i] + sin(timeSec * 0.4 + ffPhase[i]).toFloat() * 0.04f).coerceIn(0.12f, 0.88f))
            val shimmer = 0.45f + 0.55f * sin(timeSec * 2.2 + ffPhase[i]).toFloat()
            val a = (masterAlpha * (0.20f + 0.35f * treble) * shimmer).toInt().coerceIn(0, 145)
            dotPaint.color = (brightTip and 0x00FFFFFF) or (a shl 24)
            canvas.drawCircle(mx, my, density * (1.2f + ffDepth[i] * 1.6f), dotPaint)
        }
    }

    // 2. Liquid Caustics
    private fun drawLiquidCaustics(
        canvas: Canvas, width: Int, height: Int, centerY: Float,
        primary: Int, vibrant: Int, brightTip: Int,
        timeSec: Double, bass: Float, treble: Float, masterAlpha: Int, density: Float
    ) {
        val w = width.toFloat()
        val spanH = height * 0.28f
        linePaint.xfermode = screenXfer
        val steps = 28
        for (layer in 0 until 6) {
            val lFrac = layer / 5f
            val baseY = centerY + (lFrac - 0.5f) * spanH
            val amp = density * (14f + 16f * bass + layer * 2.5f)
            val freq1 = 2.4 + layer * 0.45
            val freq2 = 5.1 - layer * 0.32
            val spd1 = timeSec * (0.85 + layer * 0.12)
            val spd2 = timeSec * (-0.65 - layer * 0.08)
            workPath.reset()
            for (s in 0..steps) {
                val u = s.toFloat() / steps.toFloat()
                val x = u * w
                val y = baseY +
                    sin(u * freq1 * PI + spd1).toFloat() * amp +
                    cos(u * freq2 * PI + spd2).toFloat() * (amp * 0.45f)
                if (s == 0) workPath.moveTo(x, y) else workPath.lineTo(x, y)
            }
            val col = when (layer % 3) {
                0 -> vibrant
                1 -> brightTip
                else -> ColorUtils.blendARGB(primary, brightTip, 0.45f)
            }
            linePaint.strokeWidth = density * (4.5f + 2.5f * bass)
            linePaint.color = (col and 0x00FFFFFF) or (((masterAlpha * 0.14f).toInt().coerceIn(0, 44)) shl 24)
            canvas.drawPath(workPath, linePaint)
            linePaint.strokeWidth = density * (1.35f + 0.6f * treble)
            linePaint.color = (col and 0x00FFFFFF) or (((masterAlpha * 0.48f).toInt().coerceIn(0, 140)) shl 24)
            canvas.drawPath(workPath, linePaint)
        }
        linePaint.xfermode = null
    }

    // 3. Harmonic Lissajous Silk
    private fun drawHarmonicLissajous(
        canvas: Canvas, width: Int, height: Int, centerY: Float,
        primary: Int, vibrant: Int, brightTip: Int,
        timeSec: Double, bass: Float, mid: Float, masterAlpha: Int, density: Float
    ) {
        val cx = width * 0.5f
        val rx = width * (0.37f + 0.04f * bass)
        val ry = height * (0.145f + 0.03f * mid)
        linePaint.xfermode = screenXfer
        val pts = 96
        for (ribbon in 0 until 2) {
            val aFreq = if (ribbon == 0) 3.0 else 2.0
            val bFreq = if (ribbon == 0) 4.0 else 3.0
            val delta = timeSec * (0.32 + ribbon * 0.14) + ribbon * 1.15
            workPath.reset()
            for (k in 0..pts) {
                val t = (k.toDouble() / pts.toDouble()) * 2.0 * PI
                val x = cx + sin(aFreq * t + delta).toFloat() * rx
                val y = centerY + sin(bFreq * t + timeSec * 0.18).toFloat() * ry
                if (k == 0) workPath.moveTo(x, y) else workPath.lineTo(x, y)
            }
            val col = if (ribbon == 0) vibrant else brightTip
            linePaint.strokeWidth = density * (4.2f + 2.0f * bass)
            linePaint.color = (col and 0x00FFFFFF) or (((masterAlpha * 0.14f).toInt().coerceIn(0, 44)) shl 24)
            canvas.drawPath(workPath, linePaint)
            linePaint.strokeWidth = density * 1.4f
            linePaint.color = (col and 0x00FFFFFF) or (((masterAlpha * 0.58f).toInt().coerceIn(0, 165)) shl 24)
            canvas.drawPath(workPath, linePaint)
        }
        linePaint.xfermode = null
    }

    // 4. Magnetic Flow Field (Ferro-Silk)
    private fun drawMagneticFlowField(
        canvas: Canvas, width: Int, height: Int, centerY: Float,
        primary: Int, vibrant: Int, brightTip: Int,
        timeSec: Double, bass: Float, beatHit: Float, masterAlpha: Int, density: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        linePaint.xfermode = screenXfer
        val segLen = density * (11f + 4f * bass)
        for (i in 0 until fieldCount) {
            var x = w * fieldSeedX[i]
            var y = h * fieldSeedY[i] + sin(timeSec * 0.45 + fieldPhase[i]).toFloat() * density * 18f
            workPath.reset()
            workPath.moveTo(x, y)
            for (step in 0 until 7) {
                val nx = (x / w) * 3.2f
                val ny = (y / h) * 3.2f
                val angle = (sin(nx + timeSec * 0.55) + cos(ny - timeSec * 0.42)).toFloat() * 1.85f
                x += cos(angle) * segLen
                y += sin(angle) * segLen
                workPath.lineTo(x, y)
            }
            val col = if (i % 3 == 0) brightTip else if (i % 2 == 0) vibrant else primary
            val a = (masterAlpha * (0.28f + 0.24f * beatHit)).toInt().coerceIn(0, 145)
            linePaint.strokeWidth = density * (1.25f + 0.9f * bass)
            linePaint.color = (col and 0x00FFFFFF) or (a shl 24)
            canvas.drawPath(workPath, linePaint)
        }
        linePaint.xfermode = null
    }

    // 5. Bioluminescent Firefly Drift
    private fun drawBioluminescentFireflies(
        canvas: Canvas, width: Int, height: Int,
        vibrant: Int, brightTip: Int,
        timeSec: Double, mid: Float, treble: Float, masterAlpha: Int, density: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val warmGold = ColorUtils.blendARGB(0xFFFFD56B.toInt(), brightTip, 0.35f)
        dotPaint.xfermode = screenXfer
        for (i in 0 until fireflyCount) {
            val d = ffDepth[i]
            val ph = ffPhase[i]
            val driftX = sin(timeSec * (0.32 + d * 0.25) + ph).toFloat() * w * 0.065f
            val driftY = cos(timeSec * (0.26 + d * 0.20) + ph * 1.3).toFloat() * h * 0.045f
            val x = (w * ffX[i] + driftX).coerceIn(w * 0.04f, w * 0.96f)
            val y = (h * ffY[i] + driftY).coerceIn(h * 0.16f, h * 0.84f)
            val pulse = 0.38f + 0.62f * (0.5f + 0.5f * sin(timeSec * (1.6 + d * 1.4) + ph).toFloat())
            val col = if (ffWarm[i]) warmGold else vibrant
            val haloR = density * (5.5f + 7.5f * d) * (0.85f + 0.30f * mid)
            val haloA = (masterAlpha * 0.18f * pulse * d).toInt().coerceIn(0, 62)
            dotPaint.color = (col and 0x00FFFFFF) or (haloA shl 24)
            canvas.drawCircle(x, y, haloR, dotPaint)

            val coreR = density * (1.2f + 1.6f * d)
            val coreA = (masterAlpha * (0.65f + 0.25f * treble) * pulse).toInt().coerceIn(0, 225)
            dotPaint.color = (ColorUtils.blendARGB(col, Color.WHITE, 0.55f) and 0x00FFFFFF) or (coreA shl 24)
            canvas.drawCircle(x, y, coreR, dotPaint)
        }
        dotPaint.xfermode = null
    }

    // 6. Deep-Space Nebula & Warp Stars
    private fun drawDeepSpaceNebula(
        canvas: Canvas, width: Int, height: Int, centerY: Float,
        primary: Int, vibrant: Int, brightTip: Int,
        timeSec: Double, bass: Float, beatHit: Float, masterAlpha: Int, density: Float
    ) {
        val cx = width * 0.5f
        val maxR = maxOf(width, height) * 0.62f
        val warpBoost = 1f + bass * 1.4f + beatHit * 1.8f
        linePaint.xfermode = screenXfer
        for (i in 0 until starCount) {
            val dist = ((starRadius[i] + (timeSec * starSpeed[i]).toFloat()) % 1f).coerceIn(0.03f, 1f)
            val rNow = dist * dist * maxR
            val tailLen = density * (2.5f + 12f * dist * (0.25f + 0.75f * (warpBoost - 1f).coerceIn(0f, 1.5f)))
            val ang = starAngle[i]
            val cosA = cos(ang)
            val sinA = sin(ang)
            val x2 = cx + cosA * rNow
            val y2 = centerY + sinA * rNow
            val x1 = cx + cosA * (rNow - tailLen).coerceAtLeast(0f)
            val y1 = centerY + sinA * (rNow - tailLen).coerceAtLeast(0f)
            val alpha = (masterAlpha * (dist * 0.85f).coerceIn(0.08f, 0.85f)).toInt().coerceIn(0, 215)
            val col = if (i % 4 == 0) vibrant else if (i % 3 == 0) brightTip else Color.WHITE
            linePaint.strokeWidth = density * starSize[i] * (0.55f + 0.55f * dist)
            linePaint.color = (col and 0x00FFFFFF) or (alpha shl 24)
            canvas.drawLine(x1, y1, x2, y2, linePaint)
        }
        linePaint.xfermode = null
    }

    // 7. Breathing Golden Lotus Geometry
    private fun drawGoldenLotusBreath(
        canvas: Canvas, width: Int, height: Int, centerY: Float,
        vibrant: Int, brightTip: Int,
        timeSec: Double, bass: Float, mid: Float, masterAlpha: Int, density: Float
    ) {
        val cx = width * 0.5f
        val breath = 0.88f + 0.12f * sin(timeSec * 0.85).toFloat() + bass * 0.08f
        val baseR = width * 0.25f * breath
        val goldLine = ColorUtils.blendARGB(0xFFF59E0B.toInt(), brightTip, 0.42f)
        val rotSlow = (timeSec * 4.2).toFloat()
        linePaint.xfermode = screenXfer

        canvas.save()
        canvas.translate(cx, centerY)
        canvas.rotate(rotSlow)
        val petals = 12
        for (p in 0 until petals) {
            canvas.save()
            canvas.rotate(p * (360f / petals))
            val pLen = baseR * (if (p % 2 == 0) 1.0f else 0.76f)
            val pSpread = pLen * (0.30f + 0.05f * mid)
            workPath.reset()
            workPath.moveTo(0f, 0f)
            workPath.quadTo(-pSpread, -pLen * 0.55f, 0f, -pLen)
            workPath.quadTo(pSpread, -pLen * 0.55f, 0f, 0f)
            linePaint.strokeWidth = density * 3.4f
            linePaint.color = (vibrant and 0x00FFFFFF) or (((masterAlpha * 0.14f).toInt().coerceIn(0, 42)) shl 24)
            canvas.drawPath(workPath, linePaint)
            linePaint.strokeWidth = density * 1.15f
            linePaint.color = (goldLine and 0x00FFFFFF) or (((masterAlpha * 0.58f).toInt().coerceIn(0, 165)) shl 24)
            canvas.drawPath(workPath, linePaint)
            canvas.restore()
        }
        canvas.restore()
        linePaint.xfermode = null
    }

    // 9. Constellation Star-Mesh — drifting star nodes connected by luminous distance-faded filaments
    private fun drawConstellationMesh(
        canvas: Canvas, width: Int, height: Int,
        primary: Int, vibrant: Int, brightTip: Int,
        timeSec: Double, treble: Float, beatHit: Float, masterAlpha: Int, density: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val maxDist = w * 0.26f
        val maxDistSq = maxDist * maxDist
        for (i in 0 until meshCount) {
            val ph = meshPhase[i]
            meshCurX[i] = (w * meshBaseX[i] + sin(timeSec * 0.28 + ph).toFloat() * w * 0.07f).coerceIn(w * 0.04f, w * 0.96f)
            meshCurY[i] = (h * meshBaseY[i] + cos(timeSec * 0.23 + ph * 1.2).toFloat() * h * 0.05f).coerceIn(h * 0.16f, h * 0.84f)
        }
        linePaint.xfermode = screenXfer
        linePaint.strokeWidth = density * (0.85f + 0.5f * treble)
        for (i in 0 until meshCount) {
            val xi = meshCurX[i]; val yi = meshCurY[i]
            for (j in i + 1 until meshCount) {
                val dx = meshCurX[j] - xi
                if (abs(dx) > maxDist) continue
                val dy = meshCurY[j] - yi
                if (abs(dy) > maxDist) continue
                val dSq = dx * dx + dy * dy
                if (dSq < maxDistSq) {
                    val prox = 1f - (sqrt(dSq) / maxDist)
                    val a = (masterAlpha * prox * prox * (0.45f + 0.30f * treble)).toInt().coerceIn(0, 140)
                    if (a > 2) {
                        linePaint.color = (vibrant and 0x00FFFFFF) or (a shl 24)
                        canvas.drawLine(xi, yi, meshCurX[j], meshCurY[j], linePaint)
                    }
                }
            }
        }
        linePaint.xfermode = null

        dotPaint.xfermode = screenXfer
        for (i in 0 until meshCount) {
            val r = density * (1.8f + 1.1f * beatHit)
            val a = (masterAlpha * 0.78f).toInt().coerceIn(0, 220)
            dotPaint.color = (brightTip and 0x00FFFFFF) or (a shl 24)
            canvas.drawCircle(meshCurX[i], meshCurY[i], r, dotPaint)
        }
        dotPaint.xfermode = null
    }

    // 10. Floating Sky Lanterns — warm golden-amber lanterns rising lazily with candle-core flicker
    private fun drawFloatingLanterns(
        canvas: Canvas, width: Int, height: Int,
        vibrant: Int, brightTip: Int,
        timeSec: Double, mid: Float, masterAlpha: Int, density: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val amberGlow = ColorUtils.blendARGB(0xFFF59E0B.toInt(), vibrant, 0.22f)
        val candleCore = ColorUtils.blendARGB(0xFFFFF4D2.toInt(), brightTip, 0.25f)
        dotPaint.xfermode = screenXfer
        for (i in 0 until lanternCount) {
            val prog = ((lanY0[i] + (timeSec * lanSpeed[i]).toFloat()) % 1f)
            val y = h * (0.92f - prog * 0.78f)
            val sway = sin(timeSec * 0.55 + lanPhase[i]).toFloat() * w * 0.035f
            val x = (w * lanX[i] + sway).coerceIn(w * 0.06f, w * 0.94f)
            val env = (prog / 0.14f).coerceIn(0f, 1f) * ((1f - prog) / 0.18f).coerceIn(0f, 1f)
            if (env < 0.02f) continue
            val flicker = 0.86f + 0.14f * sin(timeSec * 4.5 + lanPhase[i]).toFloat()
            val sc = lanScale[i] * (0.75f + 0.25f * (1f - prog))
            val rx = density * 6.5f * sc
            val ry = density * 9.0f * sc

            // Warm outer lantern aura
            dotPaint.color = (amberGlow and 0x00FFFFFF) or (((masterAlpha * 0.18f * env * flicker).toInt().coerceIn(0, 56)) shl 24)
            canvas.drawCircle(x, y, ry * (2.2f + 0.35f * mid), dotPaint)
            // Soft amber paper lantern body
            dotPaint.color = (amberGlow and 0x00FFFFFF) or (((masterAlpha * 0.54f * env * flicker).toInt().coerceIn(0, 155)) shl 24)
            canvas.drawOval(x - rx, y - ry, x + rx, y + ry, dotPaint)
            // Bright candle flame core at lower center
            dotPaint.color = (candleCore and 0x00FFFFFF) or (((masterAlpha * 0.88f * env * flicker).toInt().coerceIn(0, 235)) shl 24)
            canvas.drawCircle(x, y + ry * 0.22f, rx * 0.42f, dotPaint)
        }
        dotPaint.xfermode = null
    }

    // 11. Topographic Contour Waves — illuminated elevation lines lifting gently with bass
    private fun drawTopographicWaves(
        canvas: Canvas, width: Int, height: Int, centerY: Float,
        primary: Int, vibrant: Int, brightTip: Int,
        timeSec: Double, bass: Float, mid: Float, masterAlpha: Int, density: Float
    ) {
        val w = width.toFloat()
        val spanH = height * 0.36f
        val cols = 30
        linePaint.xfermode = screenXfer
        for (row in 0 until 10) {
            val rf = row / 9f
            val baseY = centerY + (rf - 0.5f) * spanH
            val amp = density * (16f + 22f * bass) * (0.65f + 0.35f * sin(rf * PI).toFloat())
            workPath.reset()
            for (c in 0..cols) {
                val u = c.toFloat() / cols.toFloat()
                val x = u * w
                val hill = sin(u * 3.14159 * 2.2 + timeSec * 0.42 + rf * 2.1).toFloat() * amp +
                    cos(u * 3.14159 * 4.0 - timeSec * 0.28 + rf * 3.4).toFloat() * (amp * 0.38f)
                val y = baseY - hill
                if (c == 0) workPath.moveTo(x, y) else workPath.lineTo(x, y)
            }
            val col = ColorUtils.blendARGB(primary, if (row % 2 == 0) vibrant else brightTip, rf)
            val edgeFade = sin(rf * PI).toFloat().coerceIn(0.28f, 1f)
            linePaint.strokeWidth = density * (1.1f + 0.45f * mid)
            linePaint.color = (col and 0x00FFFFFF) or (((masterAlpha * 0.52f * edgeFade).toInt().coerceIn(0, 148)) shl 24)
            canvas.drawPath(workPath, linePaint)
        }
        linePaint.xfermode = null
    }

    // 12. Horizontal Aurora Silk — strictly horizontal translucent northern-lights ribbons
    private fun drawHorizontalAuroraSilk(
        canvas: Canvas, width: Int, height: Int, centerY: Float,
        primary: Int, vibrant: Int, brightTip: Int,
        timeSec: Double, bass: Float, treble: Float, masterAlpha: Int, density: Float
    ) {
        val w = width.toFloat()
        val steps = 26
        linePaint.xfermode = screenXfer
        for (band in 0 until 5) {
            val bf = (band - 2) * 0.055f
            val baseY = centerY - height * 0.08f + height * bf
            val amp = density * (12f + 14f * bass + band * 3f)
            workPath.reset()
            for (s in 0..steps) {
                val u = s.toFloat() / steps.toFloat()
                val x = u * w
                val y = baseY + sin(u * 4.2 + timeSec * (0.48 + band * 0.08) + band).toFloat() * amp
                if (s == 0) workPath.moveTo(x, y) else workPath.lineTo(x, y)
            }
            val col = when (band % 3) {
                0 -> primary
                1 -> vibrant
                else -> brightTip
            }
            // Wide soft horizontal silk veil
            linePaint.strokeWidth = density * (18f + 10f * bass)
            linePaint.color = (col and 0x00FFFFFF) or (((masterAlpha * 0.09f).toInt().coerceIn(0, 28)) shl 24)
            canvas.drawPath(workPath, linePaint)
            // Luminous inner silk thread
            linePaint.strokeWidth = density * (2.6f + 1.2f * treble)
            linePaint.color = (col and 0x00FFFFFF) or (((masterAlpha * 0.36f).toInt().coerceIn(0, 108)) shl 24)
            canvas.drawPath(workPath, linePaint)
        }
        linePaint.xfermode = null
    }

    // 13. Rainy-Night City Bokeh — velvety out-of-focus city light pools drifting lazily
    private fun drawCityNightBokeh(
        canvas: Canvas, width: Int, height: Int,
        primary: Int, vibrant: Int, brightTip: Int,
        timeSec: Double, bass: Float, mid: Float, masterAlpha: Int, density: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val warmAmber = 0xFFFFB86B.toInt()
        val coolCyan = 0xFF7DD3FC.toInt()
        dotPaint.xfermode = screenXfer
        linePaint.xfermode = screenXfer
        for (i in 0 until bokehCount) {
            val ph = bokPhase[i]
            val x = (w * bokX[i] + sin(timeSec * 0.16 + ph).toFloat() * w * 0.045f).coerceIn(0f, w)
            val y = (h * bokY[i] + cos(timeSec * 0.13 + ph).toFloat() * h * 0.035f).coerceIn(h * 0.12f, h * 0.88f)
            val r = w * bokR[i] * (0.92f + 0.14f * bass)
            val pulse = 0.65f + 0.35f * sin(timeSec * 0.75 + ph).toFloat()
            val col = when (bokTone[i]) {
                0 -> vibrant
                1 -> warmAmber
                2 -> brightTip
                else -> ColorUtils.blendARGB(primary, coolCyan, 0.45f)
            }
            val fillA = (masterAlpha * 0.095f * pulse).toInt().coerceIn(0, 30)
            dotPaint.color = (col and 0x00FFFFFF) or (fillA shl 24)
            canvas.drawCircle(x, y, r, dotPaint)

            // Delicate bokeh lens-rim highlight
            linePaint.strokeWidth = density * 1.15f
            linePaint.color = (col and 0x00FFFFFF) or (((masterAlpha * (0.16f + 0.08f * mid) * pulse).toInt().coerceIn(0, 56)) shl 24)
            canvas.drawCircle(x, y, r, linePaint)
        }
        dotPaint.xfermode = null
        linePaint.xfermode = null
    }

    // 14. Slow-Motion Ink Plumes — organic translucent veils curling from opposing corners
    private fun drawInkWaterPlumes(
        canvas: Canvas, width: Int, height: Int,
        primary: Int, vibrant: Int, brightTip: Int,
        timeSec: Double, bass: Float, mid: Float, masterAlpha: Int, density: Float
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        beamPaint.xfermode = screenXfer
        for (plume in 0 until 4) {
            val fromLeft = (plume % 2 == 0)
            val ox = if (fromLeft) -w * 0.08f else w * 1.08f
            val oy = if (fromLeft) h * (0.76f - plume * 0.08f) else h * (0.28f + plume * 0.08f)
            val reachX = w * (0.58f + 0.14f * bass + 0.08f * sin(timeSec * 0.28 + plume).toFloat())
            val reachY = h * (0.26f + 0.08f * mid)
            val tx = if (fromLeft) ox + reachX else ox - reachX
            val ty = if (fromLeft) oy - reachY else oy + reachY
            val ctrlX1 = ox + (tx - ox) * 0.35f + sin(timeSec * 0.35 + plume * 1.4).toFloat() * w * 0.12f
            val ctrlY1 = oy + (ty - oy) * 0.15f - h * 0.10f
            val ctrlX2 = ox + (tx - ox) * 0.65f + cos(timeSec * 0.30 + plume).toFloat() * w * 0.12f
            val ctrlY2 = oy + (ty - oy) * 0.85f + h * 0.10f
            workPath.reset()
            workPath.moveTo(ox, oy)
            workPath.quadTo(ctrlX1, ctrlY1, tx, ty)
            workPath.quadTo(ctrlX2, ctrlY2, ox, oy)
            workPath.close()
            val col = when (plume % 3) {
                0 -> primary
                1 -> vibrant
                else -> brightTip
            }
            val a = (masterAlpha * (0.10f + 0.06f * bass)).toInt().coerceIn(0, 38)
            beamPaint.color = (col and 0x00FFFFFF) or (a shl 24)
            canvas.drawPath(workPath, beamPaint)
        }
        beamPaint.xfermode = null
    }
}
