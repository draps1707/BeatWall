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
 * - 30 hand-crafted gallery palettes inspired by rich OLED music backdrops.
 * - Infinite deterministic OKLCH color-theory generator (Analogous Silk,
 *   Split-Complementary Drama, Monochrome Velvet, Opal Prism).
 * - True OKLab color interpolation so transitions never pass through muddy grey.
 */
object AuraPaletteEngine {

    val curatedPalettes: List<AuraPalette> = listOf(
        // Directly inspired by flagship music screenshots
        AuraPalette("Saffron Ember", 0xFF1A0904.toInt(), 0xFF6B1E08.toInt(), 0xFFD94A0A.toInt(), 0xFFFF8C42.toInt()),
        AuraPalette("Temple Gold & Obsidian", 0xFF0A0803.toInt(), 0xFF3E2D06.toInt(), 0xFFA67C08.toInt(), 0xFFF2C94C.toInt()),
        AuraPalette("Honey Mahogany", 0xFF1C0C08.toInt(), 0xFF6E3514.toInt(), 0xFFC97820.toInt(), 0xFFF5B85C.toInt()),
        AuraPalette("Velvet Burgundy", 0xFF170B10.toInt(), 0xFF4F1D2C.toInt(), 0xFF8C364A.toInt(), 0xFFD47B8E.toInt()),
        AuraPalette("Crimson Indigo", 0xFF0B0724.toInt(), 0xFF4B1278.toInt(), 0xFFC81E3C.toInt(), 0xFFFF6B81.toInt()),
        AuraPalette("Amber Dusk", 0xFF180D06.toInt(), 0xFF5C3210.toInt(), 0xFFA8621E.toInt(), 0xFFE6A556.toInt()),
        AuraPalette("Midnight Lavender", 0xFF0C1026.toInt(), 0xFF312A6E.toInt(), 0xFF7B4CA8.toInt(), 0xFFD68FD6.toInt()),

        // Rich jewel & atmospheric combinations
        AuraPalette("Emerald Abyss", 0xFF041412.toInt(), 0xFF0B4A3E.toInt(), 0xFF109874.toInt(), 0xFF5EEAD4.toInt()),
        AuraPalette("Bioluminescent Reef", 0xFF040D1C.toInt(), 0xFF0B3B66.toInt(), 0xFF0284C7.toInt(), 0xFF38BDF8.toInt()),
        AuraPalette("Volcanic Ruby", 0xFF160408.toInt(), 0xFF690B1E.toInt(), 0xFFD61F4B.toInt(), 0xFFFF758F.toInt()),
        AuraPalette("Aurora Borealis", 0xFF05101E.toInt(), 0xFF0D4E5C.toInt(), 0xFF22B598.toInt(), 0xFF818CF8.toInt()),
        AuraPalette("Royal Sapphire", 0xFF050B1F.toInt(), 0xFF152C70.toInt(), 0xFF2563EB.toInt(), 0xFF93C5FD.toInt()),
        AuraPalette("Rose Gold Silk", 0xFF1B0D12.toInt(), 0xFF6B2D3E.toInt(), 0xFFC46D7E.toInt(), 0xFFFBC4AB.toInt()),
        AuraPalette("Jade & Copper", 0xFF091412.toInt(), 0xFF1B5248.toInt(), 0xFFB85A2A.toInt(), 0xFFF0A56E.toInt()),
        AuraPalette("Solar Flare", 0xFF1A0703.toInt(), 0xFF7A1C0A.toInt(), 0xFFEA580C.toInt(), 0xFFFDE047.toInt()),
        AuraPalette("Amethyst Smoke", 0xFF10071C.toInt(), 0xFF3E186E.toInt(), 0xFF7E22CE.toInt(), 0xFFD8B4FE.toInt()),
        AuraPalette("Peacock Velvet", 0xFF04121A.toInt(), 0xFF0C4A5E.toInt(), 0xFF0D9488.toInt(), 0xFF67E8F9.toInt()),
        AuraPalette("Desert Mirage", 0xFF1C0F0A.toInt(), 0xFF70361E.toInt(), 0xFFD47A3C.toInt(), 0xFFFCD34D.toInt()),
        AuraPalette("Nordic Ice & Plum", 0xFF0D0A1A.toInt(), 0xFF3B245C.toInt(), 0xFF4F6FA8.toInt(), 0xFFBAE6FD.toInt()),
        AuraPalette("Sakura Midnight", 0xFF140914.toInt(), 0xFF571C47.toInt(), 0xFFC0397A.toInt(), 0xFFF9A8D4.toInt()),
        AuraPalette("Cobalt & Tangelo", 0xFF070E24.toInt(), 0xFF1E3A8A.toInt(), 0xFFD95B26.toInt(), 0xFFFDBA74.toInt()),
        AuraPalette("Forest Canopy Gold", 0xFF07140C.toInt(), 0xFF164A28.toInt(), 0xFF4D8B31.toInt(), 0xFFD9C756.toInt()),
        AuraPalette("Opaline Dusk", 0xFF0F1020.toInt(), 0xFF383E75.toInt(), 0xFF8B5CF6.toInt(), 0xFFFDA4AF.toInt()),
        AuraPalette("Cinnamon & Slate", 0xFF120D0C.toInt(), 0xFF47332E.toInt(), 0xFFA65233.toInt(), 0xFFE5A47A.toInt()),
        AuraPalette("Electric Orchid", 0xFF13061C.toInt(), 0xFF5B127A.toInt(), 0xFFD946EF.toInt(), 0xFFF5A9F2.toInt()),
        AuraPalette("Turquoise Obsidian", 0xFF041214.toInt(), 0xFF0A4D52.toInt(), 0xFF14B8A6.toInt(), 0xFF99F6E4.toInt()),
        AuraPalette("Sunset Terracotta", 0xFF1C0A08.toInt(), 0xFF75261C.toInt(), 0xFFD15134.toInt(), 0xFFFFA577.toInt()),
        AuraPalette("Starlight Indigo", 0xFF050816.toInt(), 0xFF1B2459.toInt(), 0xFF4338CA.toInt(), 0xFFA5B4FC.toInt()),
        AuraPalette("Champagne Noir", 0xFF0E0C0A.toInt(), 0xFF3D3428.toInt(), 0xFF9E8764.toInt(), 0xFFEBD9B4.toInt()),
        AuraPalette("Prism Violet", 0xFF0C061F.toInt(), 0xFF3A1A78.toInt(), 0xFF9333EA.toInt(), 0xFF60A5FA.toInt())
    )

    fun curatedAt(index: Int): AuraPalette {
        val safe = ((index % curatedPalettes.size) + curatedPalettes.size) % curatedPalettes.size
        return curatedPalettes[safe]
    }

    /**
     * Generates an infinite, never-repeating sequence of harmonious 4-color palettes
     * in OKLCH space using golden-angle hue progression and 4 color-theory rules.
     */
    fun generateHarmonicPalette(stepIndex: Int): AuraPalette {
        val idx = stepIndex.toLong()
        // Golden angle (~137.508 deg) guarantees maximally varied hues with zero repetition
        val baseHue = normHue(idx * 137.507764 + 24.0)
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
                // Analogous Silk (warm saffron-crimson, ocean teal-blue, etc.)
                val dir = if ((stepIndex and 1) == 0) 1.0 else -1.0
                h0 = normHue(baseHue - 18.0 * dir)
                h1 = normHue(baseHue - 6.0 * dir)
                h2 = normHue(baseHue + 18.0 * dir)
                h3 = normHue(baseHue + 38.0 * dir)
                c1 = 0.13 + 0.03 * varWave
                c2 = 0.19 + 0.03 * varWave
                c3 = 0.14
                label = "Analogous Silk"
            }
            1 -> {
                // Split-Complementary Drama (indigo + crimson, cobalt + tangelo, etc.)
                h0 = normHue(baseHue)
                h1 = normHue(baseHue + 28.0)
                h2 = normHue(baseHue + 152.0)
                h3 = normHue(baseHue + 186.0)
                c1 = 0.15
                c2 = 0.20 + 0.02 * varWave
                c3 = 0.14
                label = "Split Drama"
            }
            2 -> {
                // Monochrome Velvet (temple gold & obsidian, rose velvet, sapphire noir)
                h0 = normHue(baseHue - 8.0)
                h1 = normHue(baseHue)
                h2 = normHue(baseHue + 6.0)
                h3 = normHue(baseHue + 14.0)
                c1 = 0.11 + 0.02 * varWave
                c2 = 0.16 + 0.03 * varWave
                c3 = 0.11
                label = "Monochrome Velvet"
            }
            else -> {
                // Opal Prism (iridescent jewel triad)
                h0 = normHue(baseHue - 24.0)
                h1 = normHue(baseHue + 45.0)
                h2 = normHue(baseHue + 115.0)
                h3 = normHue(baseHue + 205.0)
                c1 = 0.14
                c2 = 0.18 + 0.02 * varWave
                c3 = 0.13
                label = "Opal Prism"
            }
        }

        val darkBase = oklchToArgb(0.145 + 0.02 * varWave, 0.045, h0)
        val midShadow = oklchToArgb(0.35 + 0.03 * varWave, c1, h1)
        val primaryGlow = oklchToArgb(0.60 + 0.04 * varWave, c2, h2)
        val accentHighlight = oklchToArgb(0.79 + 0.03 * varWave, c3, h3)
        return AuraPalette(label, darkBase, midShadow, primaryGlow, accentHighlight)
    }

    /**
     * Builds a lush 4-color AuraPalette from an active/recent song's ProcessedArt
     * so pausing music melts seamlessly into the idle Aura wallpaper.
     */
    fun fromProcessedArt(art: ProcessedArt): AuraPalette {
        val darkBase = scaleLightnessOklab(art.secondaryGlowColor, 0.28f)
        val midShadow = scaleLightnessOklab(art.secondaryGlowColor, 0.64f)
        val primaryGlow = art.primaryGlowColor
        val accentHighlight = art.lyricAccentColor
        return AuraPalette("Song Soul", darkBase, midShadow, primaryGlow, accentHighlight)
    }

    /**
     * Converts an ARGB color to linear RGB floats in [0..1] for physically smooth shader blending.
     */
    fun argbToLinearRgb(argb: Int, out: FloatArray, offset: Int = 0) {
        out[offset] = srgbToLinear(((argb ushr 16) and 0xFF) / 255f)
        out[offset + 1] = srgbToLinear(((argb ushr 8) and 0xFF) / 255f)
        out[offset + 2] = srgbToLinear((argb and 0xFF) / 255f)
    }

    /**
     * Perceptual OKLab interpolation between two ARGB colors (zero muddy grey midpoints).
     */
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

    private fun scaleLightnessOklab(argb: Int, scale: Float): Int {
        val lab = FloatArray(3)
        argbToOklab(argb, lab)
        val l = (lab[0] * scale).coerceIn(0.08f, 0.85f)
        val chromaScale = scale.coerceIn(0.42f, 1.0f)
        return oklabToArgb(l.toDouble(), (lab[1] * chromaScale).toDouble(), (lab[2] * chromaScale).toDouble())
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
