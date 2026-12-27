package com.beatwall.lyrics.spotify

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import java.util.concurrent.ConcurrentHashMap

/**
 * BeatWall v31.3.0 — Flagship One UI 8 + Album-Tinted Glass Orb Widget Renderer.
 *
 * Renders lightweight, Binder-safe bitmaps for RemoteViews and MoodMoreSheetActivity:
 * - Dynamic album-tinted smoked frosted glass cards (lets BeatWall live wallpaper shine through)
 * - Crisp rounded-square live album art (with glowing BeatFlow emblem fallback)
 * - Tactile album-pastel rounded-square Play/Pause button
 * - Bespoke One UI circular jewel orbs with vector-drawn icons and luminous active halo rings
 *
 * Never calls Bitmap.recycle() on cached/handed bitmaps so RemoteViews Binder IPC is 100% crash-free.
 */
object WidgetOrbRenderer {

    enum class OrbIcon {
        BEATFLOW,
        BHAKTI,
        VEDIC,
        SAMBALPURI,
        GOLD_2000S,
        DRIVE,
        SHAKTI,
        ODIA,
        MORE,
        MASHUPS,
        DJ_EDM,
        CLASSICAL,
        UNPLUGGED,
        SOOTHING,
        HINDI,
        SOUTH_FOLK,
        ENGLISH,
        ENERGETIC
    }

    private val orbCache = ConcurrentHashMap<String, Bitmap>()
    private val glassCache = ConcurrentHashMap<String, Bitmap>()
    private val playBtnCache = ConcurrentHashMap<String, Bitmap>()

    /**
     * Renders a translucent album-tinted frosted glass rounded card.
     * Kept compact in pixel dimensions and scaled smoothly with fitXY so Binder IPC stays tiny.
     */
    fun renderGlassCard(
        widthPx: Int,
        heightPx: Int,
        radiusPx: Float,
        albumAccent: Int
    ): Bitmap {
        val quantAccent = if (albumAccent == 0) 0 else (albumAccent and 0x00F8F8F8)
        val key = "glass_${widthPx}_${heightPx}_${radiusPx.toInt()}_$quantAccent"
        glassCache[key]?.let { if (!it.isRecycled) return it }

        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val rect = RectF(1.5f, 1.5f, widthPx - 1.5f, heightPx - 1.5f)

        // Blend dark smoked obsidian with subtle warm/cool album-art tint (~56% opacity so live wallpaper glows through)
        val baseDark = Color.rgb(16, 17, 22)
        val tintedTop: Int
        val tintedBot: Int
        if (albumAccent != 0) {
            val topRgb = ColorUtils.blendARGB(baseDark, albumAccent, 0.28f)
            val botRgb = ColorUtils.blendARGB(Color.rgb(11, 12, 16), albumAccent, 0.16f)
            tintedTop = ColorUtils.setAlphaComponent(topRgb, 152) // ~60% translucent frost
            tintedBot = ColorUtils.setAlphaComponent(botRgb, 138) // ~54% translucent frost
        } else {
            tintedTop = Color.argb(150, 20, 22, 30)
            tintedBot = Color.argb(136, 13, 14, 20)
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, widthPx.toFloat() * 0.35f, heightPx.toFloat(),
                tintedTop, tintedBot, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(rect, radiusPx, radiusPx, fillPaint)

        // Soft top-edge glass specular sheen
        val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, heightPx * 0.42f,
                Color.argb(26, 255, 255, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(rect, radiusPx, radiusPx, sheenPaint)

        // Delicate glass hairline border
        val borderColor = if (albumAccent != 0) {
            ColorUtils.setAlphaComponent(ColorUtils.blendARGB(albumAccent, Color.WHITE, 0.65f), 68)
        } else {
            Color.argb(58, 255, 255, 255)
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
            color = borderColor
        }
        canvas.drawRoundRect(rect, radiusPx, radiusPx, strokePaint)

        if (glassCache.size >= 16) {
            glassCache.keys.firstOrNull { it != key }?.let { glassCache.remove(it) }
        }
        glassCache[key] = bmp
        return bmp
    }

    /**
     * Renders a crisp rounded-square album cover thumbnail, or a warm BeatFlow emblem when idle.
     */
    fun renderRoundedAlbumArt(coverArt: Bitmap?, albumAccent: Int, sizePx: Int = 112): Bitmap {
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val radius = sizePx * 0.24f
        val rect = RectF(1f, 1f, sizePx - 1f, sizePx - 1f)

        if (coverArt != null && !coverArt.isRecycled && coverArt.width > 0 && coverArt.height > 0) {
            val shader = BitmapShader(coverArt, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val matrix = Matrix()
            val scale = maxOf(sizePx.toFloat() / coverArt.width, sizePx.toFloat() / coverArt.height)
            val dx = (sizePx - coverArt.width * scale) * 0.5f
            val dy = (sizePx - coverArt.height * scale) * 0.5f
            matrix.setScale(scale, scale)
            matrix.postTranslate(dx, dy)
            shader.setLocalMatrix(matrix)
            val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                this.shader = shader
            }
            canvas.drawRoundRect(rect, radius, radius, artPaint)
        } else {
            val cA = if (albumAccent != 0) ColorUtils.blendARGB(albumAccent, Color.parseColor("#D97706"), 0.35f)
            else Color.parseColor("#B45309")
            val cB = if (albumAccent != 0) ColorUtils.blendARGB(albumAccent, Color.parseColor("#1E1B4B"), 0.55f)
            else Color.parseColor("#1E1B4B")
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, sizePx.toFloat(), sizePx.toFloat(), cA, cB, Shader.TileMode.CLAMP)
            }
            canvas.drawRoundRect(rect, radius, radius, bgPaint)
            drawWaveGlyph(canvas, sizePx * 0.5f, sizePx * 0.5f, sizePx * 0.26f, Color.parseColor("#FEF3C7"))
        }

        // Subtle inner rim
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(64, 255, 255, 255)
        }
        canvas.drawRoundRect(rect, radius, radius, rim)
        return out
    }

    /**
     * Renders the soft album-pastel rounded-square Play/Pause hero button (YT Music + A+C fusion).
     */
    fun renderPlayPauseButton(isPlaying: Boolean, albumAccent: Int, sizePx: Int = 104): Bitmap {
        val quantAccent = if (albumAccent == 0) 0 else (albumAccent and 0x00F8F8F8)
        val key = "pp_${isPlaying}_${sizePx}_$quantAccent"
        playBtnCache[key]?.let { if (!it.isRecycled) return it }

        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val rect = RectF(2f, 2f, sizePx - 2f, sizePx - 2f)
        val radius = sizePx * 0.30f

        val fillColor = if (albumAccent != 0) {
            ColorUtils.blendARGB(albumAccent, Color.parseColor("#FFFBEB"), 0.78f)
        } else {
            Color.parseColor("#F5E6D3")
        }
        val glyphColor = if (albumAccent != 0) {
            ColorUtils.blendARGB(albumAccent, Color.parseColor("#141218"), 0.78f)
        } else {
            Color.parseColor("#1C1917")
        }

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = glyphColor
            style = Paint.Style.FILL
        }
        val cx = sizePx * 0.5f
        val cy = sizePx * 0.5f
        if (isPlaying) {
            val barW = sizePx * 0.11f
            val barH = sizePx * 0.36f
            val gap = sizePx * 0.08f
            val barR = barW * 0.45f
            canvas.drawRoundRect(cx - gap - barW, cy - barH * 0.5f, cx - gap, cy + barH * 0.5f, barR, barR, glyphPaint)
            canvas.drawRoundRect(cx + gap, cy - barH * 0.5f, cx + gap + barW, cy + barH * 0.5f, barR, barR, glyphPaint)
        } else {
            val r = sizePx * 0.21f
            val path = Path().apply {
                moveTo(cx - r * 0.65f, cy - r * 0.95f)
                lineTo(cx + r * 1.05f, cy)
                lineTo(cx - r * 0.65f, cy + r * 0.95f)
                close()
            }
            glyphPaint.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(path, glyphPaint)
        }

        if (playBtnCache.size >= 24) {
            playBtnCache.keys.firstOrNull { it != key }?.let { playBtnCache.remove(it) }
        }
        playBtnCache[key] = bmp
        return bmp
    }

    /**
     * Renders a bespoke Samsung One UI circular jewel orb with soft inner glow,
     * custom minimalist vector icon, and an optional luminous double active halo ring.
     */
    fun renderMoodOrb(
        icon: OrbIcon,
        primaryColor: Int,
        secondaryColor: Int,
        isActive: Boolean,
        sizePx: Int = 136
    ): Bitmap {
        val key = "orb_${icon.name}_${primaryColor}_${secondaryColor}_${isActive}_$sizePx"
        orbCache[key]?.let { if (!it.isRecycled) return it }

        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = sizePx * 0.5f
        val cy = sizePx * 0.5f
        val orbR = sizePx * 0.39f

        // 1. Soft luminous outer halo when this mood is currently active
        if (isActive) {
            val glowColor = ColorUtils.blendARGB(primaryColor, Color.parseColor("#FEF3C7"), 0.55f)
            val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cx, cy, sizePx * 0.50f,
                    intArrayOf(
                        ColorUtils.setAlphaComponent(glowColor, 120),
                        ColorUtils.setAlphaComponent(glowColor, 55),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0.68f, 0.86f, 1.0f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawCircle(cx, cy, sizePx * 0.50f, haloPaint)

            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = sizePx * 0.022f
                color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(primaryColor, Color.WHITE, 0.65f), 220)
            }
            canvas.drawCircle(cx, cy, orbR + sizePx * 0.055f, ringPaint)
        }

        // 2. Rich translucent jewel-toned gradient sphere
        val deepA = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(primaryColor, Color.rgb(18, 16, 22), 0.24f), 228)
        val deepB = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(secondaryColor, Color.rgb(10, 10, 14), 0.48f), 232)
        val spherePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx - orbR, cy - orbR, cx + orbR, cy + orbR,
                deepA, deepB, Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, orbR, spherePaint)

        // 3. Soft top-left glass specular highlight
        val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx - orbR * 0.34f, cy - orbR * 0.36f, orbR * 1.05f,
                Color.argb(66, 255, 255, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, orbR, specPaint)

        // 4. Delicate glass rim around orb
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = sizePx * 0.016f
            color = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(primaryColor, Color.WHITE, 0.58f), if (isActive) 210 else 110)
        }
        canvas.drawCircle(cx, cy, orbR, rimPaint)

        // 5. Crisp minimalist luminous icon inside
        val iconColor = ColorUtils.blendARGB(primaryColor, Color.WHITE, 0.78f)
        val glyphR = orbR * 0.52f
        when (icon) {
            OrbIcon.BEATFLOW -> drawWaveGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.BHAKTI -> drawCenteredSymbol(canvas, cx, cy, orbR * 0.96f, "ॐ", iconColor)
            OrbIcon.VEDIC -> drawCenteredSymbol(canvas, cx, cy, orbR * 0.78f, "वेद", iconColor)
            OrbIcon.SAMBALPURI -> drawDrumGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.GOLD_2000S -> drawVinylGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.DRIVE -> drawHighwayGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.SHAKTI -> drawTrishulGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.ODIA -> drawLotusWaveGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.MORE -> drawFourDotsGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.MASHUPS -> drawSlidersGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.DJ_EDM -> drawHeadphonesGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.CLASSICAL -> drawCenteredSymbol(canvas, cx, cy, orbR * 0.96f, "♪", iconColor)
            OrbIcon.UNPLUGGED -> drawAcousticGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.SOOTHING -> drawMoonGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.HINDI -> drawCenteredSymbol(canvas, cx, cy, orbR * 0.84f, "हिं", iconColor)
            OrbIcon.SOUTH_FOLK -> drawStarGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.ENGLISH -> drawGlobeGlyph(canvas, cx, cy, glyphR, iconColor)
            OrbIcon.ENERGETIC -> drawBoltGlyph(canvas, cx, cy, glyphR, iconColor)
        }

        if (orbCache.size >= 48) {
            orbCache.keys.firstOrNull { it != key }?.let { orbCache.remove(it) }
        }
        orbCache[key] = bmp
        return bmp
    }

    private fun strokePaint(color: Int, width: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private fun drawCenteredSymbol(canvas: Canvas, cx: Float, cy: Float, textPx: Float, symbol: String, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textAlign = Paint.Align.CENTER
            textSize = textPx
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        val fm = p.fontMetrics
        canvas.drawText(symbol, cx, cy - (fm.ascent + fm.descent) * 0.5f, p)
    }

    private fun drawWaveGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.16f)
        val heights = floatArrayOf(0.32f, 0.72f, 1.0f, 0.65f, 0.35f)
        val step = r * 0.44f
        val startX = cx - step * 2f
        for (i in heights.indices) {
            val x = startX + i * step
            val h = r * heights[i]
            canvas.drawLine(x, cy - h * 0.75f, x, cy + h * 0.75f, p)
        }
    }

    private fun drawDrumGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.12f)
        val topRect = RectF(cx - r * 0.85f, cy - r * 0.68f, cx + r * 0.85f, cy - r * 0.24f)
        canvas.drawOval(topRect, p)
        canvas.drawLine(cx - r * 0.80f, cy - r * 0.44f, cx - r * 0.64f, cy + r * 0.56f, p)
        canvas.drawLine(cx + r * 0.80f, cy - r * 0.44f, cx + r * 0.64f, cy + r * 0.56f, p)
        val botArc = RectF(cx - r * 0.64f, cy + r * 0.36f, cx + r * 0.64f, cy + r * 0.76f)
        canvas.drawArc(botArc, 0f, 180f, false, p)
        // Diagonal dhol lacing
        val lace = strokePaint(color, r * 0.08f)
        canvas.drawLine(cx - r * 0.52f, cy - r * 0.22f, cx - r * 0.18f, cy + r * 0.56f, lace)
        canvas.drawLine(cx - r * 0.18f, cy + r * 0.56f, cx + r * 0.18f, cy - r * 0.22f, lace)
        canvas.drawLine(cx + r * 0.18f, cy - r * 0.22f, cx + r * 0.50f, cy + r * 0.56f, lace)
    }

    private fun drawVinylGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val outer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = ColorUtils.setAlphaComponent(color, 230)
            style = Paint.Style.STROKE
            strokeWidth = r * 0.15f
        }
        canvas.drawCircle(cx, cy, r * 0.86f, outer)
        val groove = strokePaint(ColorUtils.setAlphaComponent(color, 145), r * 0.08f)
        val arcRect = RectF(cx - r * 0.54f, cy - r * 0.54f, cx + r * 0.54f, cy + r * 0.54f)
        canvas.drawArc(arcRect, -55f, 95f, false, groove)
        canvas.drawArc(arcRect, 125f, 95f, false, groove)
        val center = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawCircle(cx, cy, r * 0.22f, center)
    }

    private fun drawHighwayGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.13f)
        val leftRoad = Path().apply {
            moveTo(cx - r * 0.72f, cy + r * 0.82f)
            cubicTo(cx - r * 0.52f, cy + r * 0.12f, cx + r * 0.20f, cy - r * 0.12f, cx - r * 0.18f, cy - r * 0.82f)
        }
        val rightRoad = Path().apply {
            moveTo(cx + r * 0.26f, cy + r * 0.82f)
            cubicTo(cx + r * 0.44f, cy + r * 0.16f, cx + r * 0.78f, cy - r * 0.14f, cx + r * 0.36f, cy - r * 0.82f)
        }
        canvas.drawPath(leftRoad, p)
        canvas.drawPath(rightRoad, p)
        val dash = strokePaint(ColorUtils.setAlphaComponent(color, 185), r * 0.09f)
        canvas.drawLine(cx - r * 0.18f, cy + r * 0.56f, cx - r * 0.08f, cy + r * 0.28f, dash)
        canvas.drawLine(cx + r * 0.08f, cy - r * 0.02f, cx + r * 0.16f, cy - r * 0.30f, dash)
    }

    private fun drawTrishulGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.13f)
        // Central shaft
        canvas.drawLine(cx, cy - r * 0.88f, cx, cy + r * 0.86f, p)
        // Left & right prongs curving up
        val prongs = Path().apply {
            moveTo(cx - r * 0.66f, cy - r * 0.56f)
            quadTo(cx - r * 0.66f, cy + r * 0.16f, cx, cy + r * 0.14f)
            quadTo(cx + r * 0.66f, cy + r * 0.16f, cx + r * 0.66f, cy - r * 0.56f)
        }
        canvas.drawPath(prongs, p)
        // Damaru horizontal accent
        canvas.drawLine(cx - r * 0.26f, cy + r * 0.48f, cx + r * 0.26f, cy + r * 0.48f, p)
    }

    private fun drawLotusWaveGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.12f)
        // Center petal
        val mid = Path().apply {
            moveTo(cx, cy - r * 0.78f)
            quadTo(cx + r * 0.36f, cy - r * 0.18f, cx, cy + r * 0.22f)
            quadTo(cx - r * 0.36f, cy - r * 0.18f, cx, cy - r * 0.78f)
        }
        canvas.drawPath(mid, p)
        // Side petals
        val left = Path().apply {
            moveTo(cx - r * 0.10f, cy + r * 0.20f)
            quadTo(cx - r * 0.76f, cy + r * 0.04f, cx - r * 0.72f, cy - r * 0.44f)
            quadTo(cx - r * 0.32f, cy - r * 0.32f, cx - r * 0.10f, cy + r * 0.20f)
        }
        val right = Path().apply {
            moveTo(cx + r * 0.10f, cy + r * 0.20f)
            quadTo(cx + r * 0.76f, cy + r * 0.04f, cx + r * 0.72f, cy - r * 0.44f)
            quadTo(cx + r * 0.32f, cy - r * 0.32f, cx + r * 0.10f, cy + r * 0.20f)
        }
        canvas.drawPath(left, p)
        canvas.drawPath(right, p)
        // Gentle water wave below
        val wave = Path().apply {
            moveTo(cx - r * 0.72f, cy + r * 0.56f)
            quadTo(cx - r * 0.36f, cy + r * 0.38f, cx, cy + r * 0.56f)
            quadTo(cx + r * 0.36f, cy + r * 0.74f, cx + r * 0.72f, cy + r * 0.56f)
        }
        canvas.drawPath(wave, p)
    }

    private fun drawFourDotsGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val sq = r * 0.56f
        val gap = r * 0.14f
        val cr = sq * 0.28f
        canvas.drawRoundRect(cx - gap - sq, cy - gap - sq, cx - gap, cy - gap, cr, cr, fill)
        canvas.drawRoundRect(cx + gap, cy - gap - sq, cx + gap + sq, cy - gap, cr, cr, fill)
        canvas.drawRoundRect(cx - gap - sq, cy + gap, cx - gap, cy + gap + sq, cr, cr, fill)
        canvas.drawRoundRect(cx + gap, cy + gap, cx + gap + sq, cy + gap + sq, cr, cr, fill)
    }

    private fun drawSlidersGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.12f)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val xs = floatArrayOf(cx - r * 0.56f, cx, cx + r * 0.56f)
        val knobs = floatArrayOf(cy - r * 0.24f, cy + r * 0.26f, cy - r * 0.10f)
        for (i in xs.indices) {
            canvas.drawLine(xs[i], cy - r * 0.72f, xs[i], cy + r * 0.72f, p)
            canvas.drawCircle(xs[i], knobs[i], r * 0.16f, fill)
        }
    }

    private fun drawHeadphonesGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.13f)
        val arc = RectF(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.62f)
        canvas.drawArc(arc, 180f, 180f, false, p)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawRoundRect(cx - r * 0.82f, cy + r * 0.02f, cx - r * 0.44f, cy + r * 0.68f, r * 0.18f, r * 0.18f, fill)
        canvas.drawRoundRect(cx + r * 0.44f, cy + r * 0.02f, cx + r * 0.82f, cy + r * 0.68f, r * 0.18f, r * 0.18f, fill)
    }

    private fun drawAcousticGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.12f)
        canvas.drawCircle(cx - r * 0.18f, cy + r * 0.24f, r * 0.48f, p)
        canvas.drawLine(cx + r * 0.14f, cy - r * 0.12f, cx + r * 0.74f, cy - r * 0.72f, p)
        canvas.drawCircle(cx - r * 0.18f, cy + r * 0.24f, r * 0.15f, p)
    }

    private fun drawMoonGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.13f)
        val moon = Path().apply {
            val outer = RectF(cx - r * 0.72f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.72f)
            arcTo(outer, 45f, 240f, true)
            quadTo(cx - r * 0.12f, cy + r * 0.08f, cx + r * 0.51f, cy + r * 0.51f)
        }
        canvas.drawPath(moon, p)
    }

    private fun drawStarGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.12f)
        val path = Path().apply {
            moveTo(cx, cy - r * 0.82f)
            lineTo(cx + r * 0.22f, cy - r * 0.22f)
            lineTo(cx + r * 0.82f, cy)
            lineTo(cx + r * 0.22f, cy + r * 0.22f)
            lineTo(cx, cy + r * 0.82f)
            lineTo(cx - r * 0.22f, cy + r * 0.22f)
            lineTo(cx - r * 0.82f, cy)
            lineTo(cx - r * 0.22f, cy - r * 0.22f)
            close()
        }
        canvas.drawPath(path, p)
    }

    private fun drawGlobeGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = strokePaint(color, r * 0.11f)
        canvas.drawCircle(cx, cy, r * 0.76f, p)
        canvas.drawOval(RectF(cx - r * 0.36f, cy - r * 0.76f, cx + r * 0.36f, cy + r * 0.76f), p)
        canvas.drawLine(cx - r * 0.74f, cy, cx + r * 0.74f, cy, p)
    }

    private fun drawBoltGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val path = Path().apply {
            moveTo(cx + r * 0.16f, cy - r * 0.88f)
            lineTo(cx - r * 0.58f, cy + r * 0.06f)
            lineTo(cx - r * 0.04f, cy + r * 0.06f)
            lineTo(cx - r * 0.18f, cy + r * 0.88f)
            lineTo(cx + r * 0.58f, cy - r * 0.08f)
            lineTo(cx + r * 0.04f, cy - r * 0.08f)
            close()
        }
        canvas.drawPath(path, fill)
    }
}
