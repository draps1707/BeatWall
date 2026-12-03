package com.beatwall.lyrics

import android.graphics.Color
import kotlin.math.PI
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

data class AuraPalette(
    val name: String,
    val darkBase: Int,        // True deep velvety OLED shadow anchor (L ~ 0.08..0.13)
    val secondaryJewel: Int,  // Bold contrasting secondary jewel hue (L ~ 0.36..0.50)
    val primaryJewel: Int,    // Blazing primary jewel hue (L ~ 0.55..0.66)
    val accentHighlight: Int  // Localized luminous backlit hotspot (L ~ 0.78..0.88)
)

/**
 * High-contrast perceptual OKLab / OKLCH color engine modeled on BeatWall's
 * ArtEffectProcessor music aesthetic:
 * - True deep velvety shadows framing blazing, spatially-separated jewel hues.
 * - 30 hand-crafted multi-hue masterpiece palettes + infinite OKLCH harmony generator.
 * - True OKLab interpolation so transitions glow richly and never turn flat or muddy.
 */
object AuraPaletteEngine {

    val curatedPalettes: List<AuraPalette> = listOf(
        // Directly modeled on the breathtaking contrast of the flagship music screenshots
        AuraPalette("Saffron & Charcoal", 0xFF0E0503.toInt(), 0xFF7A1C06.toInt(), 0xFFFF5500.toInt(), 0xFFFFB057.toInt()),
        AuraPalette("Crimson & Royal Indigo", 0xFF07041A.toInt(), 0xFF4C14A8.toInt(), 0xFFE6194B.toInt(), 0xFFFF7A9E.toInt()),
        AuraPalette("Temple Gold & Obsidian", 0xFF080602.toInt(), 0xFF5C3E04.toInt(), 0xFFD99B08.toInt(), 0xFFFFE47A.toInt()),
        AuraPalette("Midnight Blue & Orchid", 0xFF07091C.toInt(), 0xFF1D4ED8.toInt(), 0xFFC026D3.toInt(), 0xFFF5A3F5.toInt()),
        AuraPalette("Electric Cyan & Abyss", 0xFF030B14.toInt(), 0xFF0369A1.toInt(), 0xFF06D6D6.toInt(), 0xFF99F6FF.toInt()),
        AuraPalette("Honey & Deep Mahogany", 0xFF120704.toInt(), 0xFF6B260E.toInt(), 0xFFE8871E.toInt(), 0xFFFFD37A.toInt()),
        AuraPalette("Velvet Wine & Rose", 0xFF100409.toInt(), 0xFF6E1436.toInt(), 0xFFD93860.toInt(), 0xFFFF9EB5.toInt()),

        // Dramatic multi-hue OLED masterpieces
        AuraPalette("Emerald & Cobalt", 0xFF030E12.toInt(), 0xFF1E3A8A.toInt(), 0xFF10B981.toInt(), 0xFF6EE7B7.toInt()),
        AuraPalette("Volcanic Ember", 0xFF120305.toInt(), 0xFF881337.toInt(), 0xFFFA4616.toInt(), 0xFFFDE047.toInt()),
        AuraPalette("Aurora Emerald & Violet", 0xFF050A18.toInt(), 0xFF5B21B6.toInt(), 0xFF14B8A6.toInt(), 0xFF99F6E4.toInt()),
        AuraPalette("Cobalt & Tangelo", 0xFF050B1F.toInt(), 0xFF1D4ED8.toInt(), 0xFFF95716.toInt(), 0xFFFDBA74.toInt()),
        AuraPalette("Ruby & Amethyst", 0xFF0F0416.toInt(), 0xFF6D28D9.toInt(), 0xFFE11D48.toInt(), 0xFFFDA4AF.toInt()),
        AuraPalette("Bioluminescent Teal", 0xFF020C14.toInt(), 0xFF0E7490.toInt(), 0xFF22D3EE.toInt(), 0xFFBAE6FD.toInt()),
        AuraPalette("Jade & Molten Copper", 0xFF06120F.toInt(), 0xFF0F766E.toInt(), 0xFFD95B26.toInt(), 0xFFFFC085.toInt()),
        AuraPalette("Sapphire & Neon Magenta", 0xFF06081C.toInt(), 0xFF2563EB.toInt(), 0xFFEC4899.toInt(), 0xFFF9A8D4.toInt()),
        AuraPalette("Burnished Amber & Plum", 0xFF120612.toInt(), 0xFF6B1D5C.toInt(), 0xFFE87A14.toInt(), 0xFFFDE68A.toInt()),
        AuraPalette("Deep Forest & Sunbeam", 0xFF041008.toInt(), 0xFF15803D.toInt(), 0xFF84CC16.toInt(), 0xFFFEF08A.toInt()),
        AuraPalette("Scarlet & Midnight Teal", 0xFF041014.toInt(), 0xFF0F766E.toInt(), 0xFFE62E3D.toInt(), 0xFFFF9B85.toInt()),
        AuraPalette("Ultraviolet & Coral", 0xFF0A051E.toInt(), 0xFF4F46E5.toInt(), 0xFFFF5E62.toInt(), 0xFFFFC4A3.toInt()),
        AuraPalette("Obsidian & Liquid Gold", 0xFF070604.toInt(), 0xFF45300A.toInt(), 0xFFEAB308.toInt(), 0xFFFEF3C7.toInt()),
        AuraPalette("Peacock & Royal Purple", 0xFF040D18.toInt(), 0xFF6D28D9.toInt(), 0xFF06B6D4.toInt(), 0xFF67E8F9.toInt()),
        AuraPalette("Sakura & Deep Indigo", 0xFF0B061A.toInt(), 0xFF3730A3.toInt(), 0xFFEC4899.toInt(), 0xFFFBCFE8.toInt()),
        AuraPalette("Terracotta & Slate Blue", 0xFF0D080A.toInt(), 0xFF1E40AF.toInt(), 0xFFEA580C.toInt(), 0xFFFED7AA.toInt()),
        AuraPalette("Imperial Violet & Gold", 0xFF0B0418.toInt(), 0xFF581C87.toInt(), 0xFFD97706.toInt(), 0xFFFDE68A.toInt()),
        AuraPalette("Turquoise & Crimson", 0xFF050E14.toInt(), 0xFF0D9488.toInt(), 0xFFBE123C.toInt(), 0xFF99F6E4.toInt()),
        AuraPalette("Electric Indigo & Cyan", 0xFF04071A.toInt(), 0xFF4338CA.toInt(), 0xFF0EA5E9.toInt(), 0xFF7DD3FC.toInt()),
        AuraPalette("Cinnamon & Espresso", 0xFF0E0705.toInt(), 0xFF6B2A14.toInt(), 0xFFC2592A.toInt(), 0xFFFFC196.toInt()),
        AuraPalette("Neon Orchid & Navy", 0xFF06091C.toInt(), 0xFF1E3A8A.toInt(), 0xFFD946EF.toInt(), 0xFFF5D0FE.toInt()),
        AuraPalette("Lagoon & Sunset Peach", 0xFF041016.toInt(), 0xFF0E7490.toInt(), 0xFFFB7185.toInt(), 0xFFFDE68A.toInt()),
        AuraPalette("Cosmos Indigo & Rose", 0xFF060516.toInt(), 0xFF312E81.toInt(), 0xFFE11D48.toInt(), 0xFFC4B5FD.toInt())
    )

    fun curatedAt(index: Int): AuraPalette {
        val safe = ((index % curatedPalettes.size) + curatedPalettes.size) % curatedPalettes.size
        return curatedPalettes[safe]
    }

    /**
     * Infinite OKLCH color-theory engine guaranteed to produce bold, high-contrast
     * multi-hue OLED jewel combinations (never flat pastel or muddy grey).
     */
    fun generateHarmonicPalette(stepIndex: Int): AuraPalette {
        val idx = stepIndex.toLong()
        val baseHue = normHue(idx * 137.507764 + 18.0)
        val scheme = ((stepIndex % 3) + 3) % 3
        val varWave = sin(stepIndex * 1.6180339)

        val hDark: Double
        val hSec: Double
        val hPri: Double
        val hAcc: Double
        val label: String

        when (scheme) {
            0 -> {
                // Split-Complementary Drama (e.g. Royal Indigo + Blazing Crimson + Warm Rose)
                hDark = normHue(baseHue)
                hSec = normHue(baseHue + 16.0)
                hPri = normHue(baseHue + 150.0)
                hAcc = normHue(baseHue + 180.0)
                label = "Split Drama"
            }
            1 -> {
                // Triadic Jewel Contrast (e.g. Deep Cobalt + Vibrant Emerald + Warm Gold)
                hDark = normHue(baseHue - 15.0)
                hSec = normHue(baseHue + 115.0)
                hPri = normHue(baseHue + 235.0)
                hAcc = normHue(baseHue + 265.0)
                label = "Jewel Triad"
            }
            else -> {
                // Rich Analogous Fire / Ocean (deep shadow + bold shift + blazing core)
                val dir = if ((stepIndex and 1) == 0) 1.0 else -1.0
                hDark = normHue(baseHue - 35.0 * dir)
                hSec = normHue(baseHue - 18.0 * dir)
                hPri = normHue(baseHue + 26.0 * dir)
                hAcc = normHue(baseHue + 52.0 * dir)
                label = "Velvet Flame"
            }
        }

        // Strict high-contrast OLED dynamic range: deep velvet shadow + vivid jewel hues
        val darkBase = oklchToArgb(0.105 + 0.015 * varWave, 0.048, hDark)
        val secondaryJewel = oklchToArgb(0.41 + 0.04 * varWave, 0.19, hSec)
        val primaryJewel = oklchToArgb(0.60 + 0.04 * varWave, 0.23, hPri)
        val accentHighlight = oklchToArgb(0.82 + 0.03 * varWave, 0.15, hAcc)
        return AuraPalette(label, darkBase, secondaryJewel, primaryJewel, accentHighlight)
    }

    /**
     * Faithfully translates an active song's ProcessedArt into the same high-contrast
     * 4-stop OLED jewel profile so pausing music feels completely seamless.
     */
    fun fromProcessedArt(art: ProcessedArt): AuraPalette {
        val darkBase = tuneLightnessOklab(art.secondaryGlowColor, minL = 0.08f, maxL = 0.14f, chromaBoost = 0.90f)
        val secondaryJewel = tuneLightnessOklab(art.secondaryGlowColor, minL = 0.34f, maxL = 0.48f, chromaBoost = 1.25f)
        val primaryJewel = tuneLightnessOklab(art.primaryGlowColor, minL = 0.54f, maxL = 0.66f, chromaBoost = 1.28f)
        val accentHighlight = tuneLightnessOklab(art.lyricAccentColor, minL = 0.78f, maxL = 0.88f, chromaBoost = 1.10f)
        return AuraPalette("Song Soul", darkBase, secondaryJewel, primaryJewel, accentHighlight)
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
        val a = (lab[1] * chromaBoost).coerceIn(-0.30f, 0.30f)
        val b = (lab[2] * chromaBoost).coerceIn(-0.30f, 0.30f)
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
