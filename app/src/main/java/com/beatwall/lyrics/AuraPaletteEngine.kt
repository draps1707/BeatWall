package com.beatwall.lyrics

import android.graphics.Color
import kotlin.math.PI
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

data class AuraPalette(
    val name: String,
    val darkBase: Int,
    val midShadow: Int,
    val primaryGlow: Int,
    val accentHighlight: Int
)

/**
 * Perceptual OKLab / OKLCH color engine powering Luminous Aura:
 * - 30 hand-crafted radiant jewel palettes inspired by flagship OLED music backdrops.
 * - Infinite deterministic OKLCH color-theory generator (Analogous Silk,
 *   Split-Complementary Drama, Luminous Velvet, Opal Prism).
 * - True OKLab color interpolation so transitions glow vibrantly and never turn muddy grey.
 */
object AuraPaletteEngine {

    val curatedPalettes: List<AuraPalette> = listOf(
        // Directly calibrated to the vibrant, luminous richness of the music backdrops
        AuraPalette("Saffron Ember", 0xFF3D1105.toInt(), 0xFFA82C0B.toInt(), 0xFFF25C0C.toInt(), 0xFFFFAB5E.toInt()),
        AuraPalette("Temple Gold", 0xFF211804.toInt(), 0xFF6B4F08.toInt(), 0xFFC79710.toInt(), 0xFFFFDF73.toInt()),
        AuraPalette("Honey Mahogany", 0xFF3A1A0D.toInt(), 0xFF9E511B.toInt(), 0xFFE3922B.toInt(), 0xFFFFCF7D.toInt()),
        AuraPalette("Velvet Rose", 0xFF2D121D.toInt(), 0xFF7A2842.toInt(), 0xFFB84764.toInt(), 0xFFF29BB0.toInt()),
        AuraPalette("Crimson Indigo", 0xFF190E47.toInt(), 0xFF6A1DA8.toInt(), 0xFFE6274D.toInt(), 0xFFFF8599.toInt()),
        AuraPalette("Electric Cyan", 0xFF072336.toInt(), 0xFF0A6685.toInt(), 0xFF14B4D4.toInt(), 0xFF8CEBFF.toInt()),
        AuraPalette("Midnight Lavender", 0xFF1B1E4A.toInt(), 0xFF53409E.toInt(), 0xFF9B64CC.toInt(), 0xFFECB0EB.toInt()),

        // Radiant jewel & atmospheric combinations
        AuraPalette("Emerald Glow", 0xFF072923.toInt(), 0xFF10755F.toInt(), 0xFF1CC796.toInt(), 0xFF8FF7DB.toInt()),
        AuraPalette("Ocean Sapphire", 0xFF0A1D42.toInt(), 0xFF1452A8.toInt(), 0xFF2589F5.toInt(), 0xFF93D1FF.toInt()),
        AuraPalette("Volcanic Ruby", 0xFF360813.toInt(), 0xFF991230.toInt(), 0xFFF02B5B.toInt(), 0xFFFF94AC.toInt()),
        AuraPalette("Aurora Silk", 0xFF0C223B.toInt(), 0xFF157A8C.toInt(), 0xFF34D3A8.toInt(), 0xFFA5B4FC.toInt()),
        AuraPalette("Tangerine Flare", 0xFF421208.toInt(), 0xFFB83512.toInt(), 0xFFFF6D2E.toInt(), 0xFFFFCF75.toInt()),
        AuraPalette("Rose Gold Silk", 0xFF381622.toInt(), 0xFF943D56.toInt(), 0xFFE07D92.toInt(), 0xFFFFD4C2.toInt()),
        AuraPalette("Jade & Copper", 0xFF122B27.toInt(), 0xFF257566.toInt(), 0xFFD96F36.toInt(), 0xFFFFBD8A.toInt()),
        AuraPalette("Solar Amber", 0xFF3D1405.toInt(), 0xFFA8320D.toInt(), 0xFFFA7316.toInt(), 0xFFFFEA70.toInt()),
        AuraPalette("Amethyst Glow", 0xFF230E3D.toInt(), 0xFF6026A6.toInt(), 0xFFA23DF2.toInt(), 0xFFE6C7FF.toInt()),
        AuraPalette("Peacock Lagoon", 0xFF082636.toInt(), 0xFF116D87.toInt(), 0xFF14B8A6.toInt(), 0xFF8EF5FF.toInt()),
        AuraPalette("Desert Gold", 0xFF381B10.toInt(), 0xFF9E4C28.toInt(), 0xFFEB9044.toInt(), 0xFFFFE180.toInt()),
        AuraPalette("Nordic Frost & Plum", 0xFF1D1538.toInt(), 0xFF56368A.toInt(), 0xFF6691DB.toInt(), 0xFFCDEEFF.toInt()),
        AuraPalette("Sakura Dusk", 0xFF2E122D.toInt(), 0xFF852B6B.toInt(), 0xFFE34B95.toInt(), 0xFFFFBFE0.toInt()),
        AuraPalette("Cobalt & Sunset", 0xFF111E4D.toInt(), 0xFF2B54C4.toInt(), 0xFFEB6B34.toInt(), 0xFFFFCA8C.toInt()),
        AuraPalette("Canopy Sunbeam", 0xFF0F2B1A.toInt(), 0xFF247541.toInt(), 0xFF6AB545.toInt(), 0xFFEDE079.toInt()),
        AuraPalette("Opaline Dream", 0xFF1D1F40.toInt(), 0xFF515AA8.toInt(), 0xFFA473FF.toInt(), 0xFFFFB5C2.toInt()),
        AuraPalette("Cinnamon Rose", 0xFF2B1815.toInt(), 0xFF78453B.toInt(), 0xFFC96844.toInt(), 0xFFFFBD96.toInt()),
        AuraPalette("Electric Orchid", 0xFF2A0D3D.toInt(), 0xFF831FB0.toInt(), 0xFFE855FA.toInt(), 0xFFFFBDFC.toInt()),
        AuraPalette("Turquoise Dream", 0xFF08262B.toInt(), 0xFF107880.toInt(), 0xFF1FD6C1.toInt(), 0xFFB0FFF2.toInt()),
        AuraPalette("Terracotta Glow", 0xFF3B1410.toInt(), 0xFFA33829.toInt(), 0xFFEB6847.toInt(), 0xFFFFBA91.toInt()),
        AuraPalette("Starlight Indigo", 0xFF0E1538.toInt(), 0xFF2F3F99.toInt(), 0xFF5E52ED.toInt(), 0xFFBFCBFF.toInt()),
        AuraPalette("Champagne Silk", 0xFF261F18.toInt(), 0xFF6B5942.toInt(), 0xFFC2A77D.toInt(), 0xFFFFECC9.toInt()),
        AuraPalette("Prism Violet", 0xFF1D0E47.toInt(), 0xFF5729B0.toInt(), 0xFFA84AF7.toInt(), 0xFF85C2FF.toInt())
    )

    fun curatedAt(index: Int): AuraPalette {
        val safe = ((index % curatedPalettes.size) + curatedPalettes.size) % curatedPalettes.size
        return curatedPalettes[safe]
    }

    /**
     * Generates an infinite, never-repeating sequence of radiant, harmonious 4-color palettes
     * in OKLCH space using golden-angle hue progression and 4 color-theory rules.
     */
    fun generateHarmonicPalette(stepIndex: Int): AuraPalette {
        val idx = stepIndex.toLong()
        val baseHue = normHue(idx * 137.507764 + 28.0)
        val scheme = ((stepIndex % 4) + 4) % 4
        val varWave = sin(stepIndex * 1.6180339)

        val h0: Double
        val h1: Double
        val h2: Double
        val h3: Double
        val c1: Double
        val c2: Double
        val c3: Double
        val label: String

        when (scheme) {
            0 -> {
                val dir = if ((stepIndex and 1) == 0) 1.0 else -1.0
                h0 = normHue(baseHue - 18.0 * dir)
                h1 = normHue(baseHue - 5.0 * dir)
                h2 = normHue(baseHue + 18.0 * dir)
                h3 = normHue(baseHue + 38.0 * dir)
                c1 = 0.16 + 0.03 * varWave
                c2 = 0.22 + 0.03 * varWave
                c3 = 0.15
                label = "Analogous Silk"
            }
            1 -> {
                h0 = normHue(baseHue)
                h1 = normHue(baseHue + 28.0)
                h2 = normHue(baseHue + 148.0)
                h3 = normHue(baseHue + 182.0)
                c1 = 0.17
                c2 = 0.22 + 0.02 * varWave
                c3 = 0.15
                label = "Split Drama"
            }
            2 -> {
                h0 = normHue(baseHue - 8.0)
                h1 = normHue(baseHue)
                h2 = normHue(baseHue + 8.0)
                h3 = normHue(baseHue + 16.0)
                c1 = 0.14 + 0.02 * varWave
                c2 = 0.19 + 0.03 * varWave
                c3 = 0.12
                label = "Luminous Velvet"
            }
            else -> {
                h0 = normHue(baseHue - 22.0)
                h1 = normHue(baseHue + 44.0)
                h2 = normHue(baseHue + 114.0)
                h3 = normHue(baseHue + 202.0)
                c1 = 0.16
                c2 = 0.21 + 0.02 * varWave
                c3 = 0.14
                label = "Opal Prism"
            }
        }

        // Rich, glowing lightness curve (vibrant and luminous, never dark mud)
        val darkBase = oklchToArgb(0.24 + 0.03 * varWave, 0.075, h0)
        val midShadow = oklchToArgb(0.46 + 0.04 * varWave, c1, h1)
        val primaryGlow = oklchToArgb(0.67 + 0.04 * varWave, c2, h2)
        val accentHighlight = oklchToArgb(0.84 + 0.03 * varWave, c3, h3)
        return AuraPalette(label, darkBase, midShadow, primaryGlow, accentHighlight)
    }

    /**
     * Builds a radiant, faithful 4-color AuraPalette from an active/recent song's ProcessedArt
     * so pausing music melts into the exact same glowing mood without ever turning dark/muddy.
     */
    fun fromProcessedArt(art: ProcessedArt): AuraPalette {
        val darkBase = tuneLightnessOklab(art.secondaryGlowColor, minL = 0.22f, maxL = 0.34f, chromaBoost = 1.08f)
        val midShadow = tuneLightnessOklab(art.secondaryGlowColor, minL = 0.42f, maxL = 0.56f, chromaBoost = 1.15f)
        val primaryGlow = tuneLightnessOklab(art.primaryGlowColor, minL = 0.60f, maxL = 0.74f, chromaBoost = 1.18f)
        val accentHighlight = tuneLightnessOklab(art.lyricAccentColor, minL = 0.78f, maxL = 0.90f, chromaBoost = 1.05f)
        return AuraPalette("Song Soul", darkBase, midShadow, primaryGlow, accentHighlight)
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
