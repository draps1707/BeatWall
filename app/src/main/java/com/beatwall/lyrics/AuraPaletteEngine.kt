package com.beatwall.lyrics

import android.graphics.Color
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

data class AuraPalette(
    val name: String,
    val c0: Int, // Deep velvety anchor (dark obsidian / indigo / wine / slate)
    val c1: Int, // Bold cool/deep jewel (sapphire, royal violet, cobalt, teal)
    val c2: Int, // Bold warm fire/gold (saffron, amber-gold, coral, scarlet)
    val c3: Int, // Electric contrasting accent (hot magenta, cyan, crimson, emerald)
    val c4: Int, // Secondary opposing mid-jewel (plum, ochre, turquoise, orchid)
    val c5: Int  // Soft luminous mist / warm-pearl / sky highlight
)

/**
 * 6-Color Painterly Tapestry Engine in OKLab / OKLCH:
 * - Every palette carries 6 genuinely distinct, contrasting color zones (deep anchor,
 *   cool jewel, warm fire/gold, electric accent, secondary mid-jewel, luminous mist)
 *   so the screen ALWAYS looks like a multi-color blurred masterpiece—never a 1-hue gradient.
 * - 24 hand-crafted tapestries inspired directly by the multi-color music backdrops,
 *   woven seamlessly with an infinite 6-color OKLCH harmony generator.
 */
object AuraPaletteEngine {

    val curatedPalettes: List<AuraPalette> = listOf(
        // Directly modeled on the breathtaking multi-color music screenshots
        AuraPalette(
            "Shree Ram Janki Prism",
            0xFF140826.toInt(), 0xFF4323A8.toInt(), 0xFFFA6846.toInt(),
            0xFFE81CE8.toInt(), 0xFF38BDF8.toInt(), 0xFFFFBA96.toInt()
        ),
        AuraPalette(
            "Kaalbhairav Cosmos",
            0xFF0A1026.toInt(), 0xFF0B4F9E.toInt(), 0xFFE8885C.toInt(),
            0xFFD4246E.toInt(), 0xFF4A257A.toInt(), 0xFFB8D4EB.toInt()
        ),
        AuraPalette(
            "Bhajan Clubbing Kaleidoscope",
            0xFF1B122E.toInt(), 0xFF147A9E.toInt(), 0xFFF2BD2E.toInt(),
            0xFFC4328A.toInt(), 0xFFE65C24.toInt(), 0xFFD9C7B2.toInt()
        ),
        AuraPalette(
            "Mangalam Sapphire & Gold",
            0xFF0B1424.toInt(), 0xFF184E8A.toInt(), 0xFFD98E42.toInt(),
            0xFF6B3BA8.toInt(), 0xFFC77368.toInt(), 0xFFD4B59E.toInt()
        ),
        AuraPalette(
            "Aigiri Nandini Flame",
            0xFF1C0908.toInt(), 0xFF7D1A1A.toInt(), 0xFFF5740A.toInt(),
            0xFFD9261C.toInt(), 0xFFC48B1A.toInt(), 0xFFFFC166.toInt()
        ),
        AuraPalette(
            "Shiv Tandav Ember",
            0xFF120C08.toInt(), 0xFF6E1118.toInt(), 0xFFE82414.toInt(),
            0xFF9E7B22.toInt(), 0xFFB84514.toInt(), 0xFFE6B86E.toInt()
        ),
        AuraPalette(
            "Around the World Neon",
            0xFF0B0624.toInt(), 0xFF5A18C4.toInt(), 0xFFE61E3C.toInt(),
            0xFFD926A9.toInt(), 0xFF1E3A8A.toInt(), 0xFFFF8CA8.toInt()
        ),
        AuraPalette(
            "Peacock & Sunset",
            0xFF061621.toInt(), 0xFF0B7285.toInt(), 0xFFFF6B35.toInt(),
            0xFF7C3AED.toInt(), 0xFF14B8A6.toInt(), 0xFFFDE08A.toInt()
        ),
        AuraPalette(
            "Aurora Jewel Tapestry",
            0xFF060E1F.toInt(), 0xFF1D4ED8.toInt(), 0xFF22D3EE.toInt(),
            0xFF10B981.toInt(), 0xFFA855F7.toInt(), 0xFFC4B5FD.toInt()
        ),
        AuraPalette(
            "Opal Stained Glass",
            0xFF120A24.toInt(), 0xFF2563EB.toInt(), 0xFFF59E0B.toInt(),
            0xFFEC4899.toInt(), 0xFF06B6D4.toInt(), 0xFFFBCFE8.toInt()
        ),
        AuraPalette(
            "Himalayan Dawn",
            0xFF0E1326.toInt(), 0xFF3730A3.toInt(), 0xFFFB923C.toInt(),
            0xFFE11D48.toInt(), 0xFF0EA5E9.toInt(), 0xFFFEE2B3.toInt()
        ),
        AuraPalette(
            "Kyoto Lantern Silk",
            0xFF140812.toInt(), 0xFF1E3A5F.toInt(), 0xFFEF4444.toInt(),
            0xFFF59E0B.toInt(), 0xFF9D174D.toInt(), 0xFFFDA4AF.toInt()
        ),
        AuraPalette(
            "Coral Reef & Abyss",
            0xFF04141C.toInt(), 0xFF0284C7.toInt(), 0xFFFB7185.toInt(),
            0xFF2DD4BF.toInt(), 0xFF6366F1.toInt(), 0xFFFDE68A.toInt()
        ),
        AuraPalette(
            "Imperial Velvet",
            0xFF12061A.toInt(), 0xFF581C87.toInt(), 0xFFEAB308.toInt(),
            0xFFBE123C.toInt(), 0xFF1D4ED8.toInt(), 0xFFF3E8FF.toInt()
        ),
        AuraPalette(
            "Northern Lights & Ember",
            0xFF05101A.toInt(), 0xFF0D9488.toInt(), 0xFFEA580C.toInt(),
            0xFF38BDF8.toInt(), 0xFF7E22CE.toInt(), 0xFF99F6E4.toInt()
        ),
        AuraPalette(
            "Tropical Lagoon Dusk",
            0xFF071A1E.toInt(), 0xFF0E7490.toInt(), 0xFFF97316.toInt(),
            0xFFD946EF.toInt(), 0xFF10B981.toInt(), 0xFFFED7AA.toInt()
        ),
        AuraPalette(
            "Rose Quartz & Sapphire",
            0xFF0B1026.toInt(), 0xFF1D4ED8.toInt(), 0xFFF472B6.toInt(),
            0xFF8B5CF6.toInt(), 0xFFEA580C.toInt(), 0xFFE0F2FE.toInt()
        ),
        AuraPalette(
            "Saffron & Peacock",
            0xFF0A1418.toInt(), 0xFF0F766E.toInt(), 0xFFF97316.toInt(),
            0xFF2563EB.toInt(), 0xFFD97706.toInt(), 0xFFFEF08A.toInt()
        ),
        AuraPalette(
            "Amethyst & Molten Gold",
            0xFF120821.toInt(), 0xFF6D28D9.toInt(), 0xFFF59E0B.toInt(),
            0xFFEC4899.toInt(), 0xFF0284C7.toInt(), 0xFFFEF3C7.toInt()
        ),
        AuraPalette(
            "Nordic Ice & Crimson",
            0xFF0A1221.toInt(), 0xFF0369A1.toInt(), 0xFFE11D48.toInt(),
            0xFF7DD3FC.toInt(), 0xFF4F46E5.toInt(), 0xFFFFCDD2.toInt()
        ),
        AuraPalette(
            "Emerald & Sunset Orchid",
            0xFF061614.toInt(), 0xFF059669.toInt(), 0xFFFB923C.toInt(),
            0xFFC026D3.toInt(), 0xFF0284C7.toInt(), 0xFFF5D0FE.toInt()
        ),
        AuraPalette(
            "Starlight Nebula",
            0xFF07071A.toInt(), 0xFF312E81.toInt(), 0xFFEC4899.toInt(),
            0xFF06B6D4.toInt(), 0xFFF59E0B.toInt(), 0xFFDDD6FE.toInt()
        ),
        AuraPalette(
            "Mediterranean Dusk",
            0xFF0D1426.toInt(), 0xFF1E40AF.toInt(), 0xFFE86A33.toInt(),
            0xFF0D9488.toInt(), 0xFF9333EA.toInt(), 0xFFFDE68A.toInt()
        ),
        AuraPalette(
            "Golden Hour Prism",
            0xFF1A0B14.toInt(), 0xFF6B21A8.toInt(), 0xFFF59E0B.toInt(),
            0xFFEF4444.toInt(), 0xFF0EA5E9.toInt(), 0xFFFFEDD5.toInt()
        )
    )

    fun curatedAt(index: Int): AuraPalette {
        val safe = ((index % curatedPalettes.size) + curatedPalettes.size) % curatedPalettes.size
        return curatedPalettes[safe]
    }

    /**
     * Infinite 6-color OKLCH painterly tapestry generator:
     * Always spans cool + warm + contrasting jewel + luminous mist across the color wheel
     * so every frame feels like a multi-color gallery piece—never a single-hue gradient.
     */
    fun generateHarmonicPalette(stepIndex: Int): AuraPalette {
        val idx = stepIndex.toLong()
        val baseHue = normHue(idx * 137.507764 + 19.0)
        val varWave = sin(stepIndex * 1.6180339)

        val h0 = normHue(baseHue)                  // Deep velvety anchor
        val h1 = normHue(baseHue + 24.0)           // Deep cool/rich jewel
        val h2 = normHue(baseHue + 148.0)          // Opposing warm/cool contrast
        val h3 = normHue(baseHue + 220.0)          // Electric third hue
        val h4 = normHue(baseHue + 92.0)           // Rich bridge jewel
        val h5 = normHue(baseHue + 182.0)          // Soft luminous mist

        val c0 = oklchToArgb(0.13 + 0.02 * varWave, 0.055, h0)
        val c1 = oklchToArgb(0.42 + 0.04 * varWave, 0.18, h1)
        val c2 = oklchToArgb(0.62 + 0.04 * varWave, 0.21, h2)
        val c3 = oklchToArgb(0.56 + 0.04 * varWave, 0.22, h3)
        val c4 = oklchToArgb(0.50 + 0.04 * varWave, 0.17, h4)
        val c5 = oklchToArgb(0.80 + 0.03 * varWave, 0.11, h5)
        return AuraPalette("Painterly Harmony", c0, c1, c2, c3, c4, c5)
    }

    /**
     * Multi-color Song-Soul Inheritance:
     * Anchors 3 nodes to the song's exact colors and synthesizes 3 complementary
     * jewel nodes so even a monochrome song (e.g. green-only cover) blooms into
     * a breathtaking 6-color tapestry on pause instead of a single-hue gradient.
     */
    fun fromProcessedArt(art: ProcessedArt): AuraPalette {
        val priLab = FloatArray(3)
        argbToOklab(art.primaryGlowColor, priLab)
        val priHue = normHue(atan2(priLab[2].toDouble(), priLab[1].toDouble()) * (180.0 / PI))

        val c0 = tuneLightnessOklab(art.secondaryGlowColor, minL = 0.10f, maxL = 0.16f, chromaBoost = 0.95f)
        val c1 = tuneLightnessOklab(art.secondaryGlowColor, minL = 0.36f, maxL = 0.50f, chromaBoost = 1.22f)
        val c2 = tuneLightnessOklab(art.primaryGlowColor, minL = 0.56f, maxL = 0.68f, chromaBoost = 1.24f)
        // Contrasting complementary & triadic jewels so the canvas always has rich multi-color depth
        val c3 = oklchToArgb(0.54, 0.20, normHue(priHue + 145.0))
        val c4 = oklchToArgb(0.46, 0.18, normHue(priHue - 85.0))
        val c5 = tuneLightnessOklab(art.lyricAccentColor, minL = 0.76f, maxL = 0.86f, chromaBoost = 0.95f)
        return AuraPalette("Song Tapestry", c0, c1, c2, c3, c4, c5)
    }

    fun argbToLinearRgb(argb: Int, out: FloatArray, offset: Int = 0) {
        out[offset] = srgbToLinear(((argb ushr 16) and 0xFF) / 255f)
        out[offset + 1] = srgbToLinear(((argb ushr 8) and 0xFF) / 255f)
        out[offset + 2] = srgbToLinear((argb and 0xFF) / 255f)
    }

    fun lerpOklab(c1: Int, c2: Int, t: Float, scratchA: FloatArray, scratchB: FloatArray): Int {
        val f = t.coerceIn(0f, 1f)
        if (f <= 0.001f) return c1
        if (f >= 0.999f) return c2
        argbToOklab(c1, scratchA)
        argbToOklab(c2, scratchB)
        val l = scratchA[0] + (scratchB[0] - scratchA[0]) * f
        val a = scratchA[1] + (scratchB[1] - scratchA[1]) * f
        val b = scratchA[2] + (scratchB[2] - scratchA[2]) * f
        return oklabToArgb(l.toDouble(), a.toDouble(), b.toDouble())
    }

    private fun tuneLightnessOklab(argb: Int, minL: Float, maxL: Float, chromaBoost: Float): Int {
        val lab = FloatArray(3)
        argbToOklab(argb, lab)
        val l = lab[0].coerceIn(minL, maxL)
        val a = (lab[1] * chromaBoost).coerceIn(-0.28f, 0.28f)
        val b = (lab[2] * chromaBoost).coerceIn(-0.28f, 0.28f)
        return oklabToArgb(l.toDouble(), a.toDouble(), b.toDouble())
    }

    private fun normHue(deg: Double): Double {
        var h = deg % 360.0
        if (h < 0.0) h += 360.0
        return h
    }

    private fun srgbToLinear(c: Float): Float {
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    private fun linearToSrgb(c: Double): Int {
        val clamped = c.coerceIn(0.0, 1.0)
        val s = if (clamped <= 0.0031308) 12.92 * clamped else 1.055 * clamped.pow(1.0 / 2.4) - 0.055
        return (s * 255.0 + 0.5).toInt().coerceIn(0, 255)
    }

    private fun argbToOklab(argb: Int, out: FloatArray) {
        val r = srgbToLinear(((argb ushr 16) and 0xFF) / 255f).toDouble()
        val g = srgbToLinear(((argb ushr 8) and 0xFF) / 255f).toDouble()
        val b = srgbToLinear((argb and 0xFF) / 255f).toDouble()

        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)

        out[0] = (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s).toFloat()
        out[1] = (1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s).toFloat()
        out[2] = (0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s).toFloat()
    }

    private fun oklchToArgb(L: Double, C: Double, hueDeg: Double): Int {
        val rad = hueDeg * (PI / 180.0)
        return oklabToArgb(L, C * cos(rad), C * sin(rad))
    }

    private fun oklabToArgb(L: Double, a: Double, b: Double): Int {
        val l_ = L + 0.3963377774 * a + 0.2158037573 * b
        val m_ = L - 0.1055613458 * a - 0.0638541728 * b
        val s_ = L - 0.0894841775 * a - 1.2914855480 * b

        val l = l_ * l_ * l_
        val m = m_ * m_ * m_
        val s = s_ * s_ * s_

        val rLin = +4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s
        val gLin = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s
        val bLin = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s

        return Color.argb(255, linearToSrgb(rLin), linearToSrgb(gLin), linearToSrgb(bLin))
    }
}
