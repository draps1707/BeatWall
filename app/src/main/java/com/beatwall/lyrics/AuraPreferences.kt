package com.beatwall.lyrics

import android.content.Context

enum class WallpaperMode(val id: Int, val title: String) {
    AURA(0, "4K Gallery"),
    BIOMES(1, "Living Biomes");

    companion object {
        // Any legacy COSMIC(2) preference migrates cleanly back to AURA
        fun fromId(id: Int): WallpaperMode = values().firstOrNull { it.id == id } ?: AURA
    }
}

enum class AuraStyle(val id: Int, val title: String, val subtitle: String) {
    LIVING_GALLERY(0, "Living Gallery (Auto-Morph)", "Smoothly morphs across all 5 fluid textures"),
    LIQUID_VELVET(1, "Liquid Velvet", "Deep organic shadows & glowing jewel pools"),
    SILK_AURORA(2, "Silk Aurora Veil", "Wide translucent light ribbons over OLED dark"),
    SMOKED_BOKEH(3, "Smoked Glass & Bokeh", "Dreamy out-of-focus prismatic light orbs"),
    FLUID_MARBLE(4, "Fluid Onyx & Marble", "Backlit mineral veins gliding like oil on water"),
    AMBIENT_MONOLITH(5, "Ambient Monolith", "Serene breathing vertical luminous column");

    companion object {
        fun fromId(id: Int): AuraStyle = values().firstOrNull { it.id == id } ?: LIVING_GALLERY
    }
}

enum class AuraColorMode(val id: Int, val title: String) {
    ENDLESS_HARMONY(0, "Endless Harmony (Infinite OKLCH)"),
    CURATED_FLOW(1, "Curated Masterpieces (Auto-Flow)"),
    FIXED_PALETTE(2, "Pinned Palette");

    companion object {
        fun fromId(id: Int): AuraColorMode = values().firstOrNull { it.id == id } ?: ENDLESS_HARMONY
    }
}

enum class AuraMotionSpeed(val id: Int, val title: String, val multiplier: Float) {
    ULTRA_SLOW(0, "Ultra-Slow (Meditative)", 0.55f),
    GENTLE(1, "Gentle (Balanced)", 1.00f),
    ALIVE(2, "Alive (Energetic)", 1.55f);

    companion object {
        fun fromId(id: Int): AuraMotionSpeed = values().firstOrNull { it.id == id } ?: GENTLE
    }
}

data class AuraConfig(
    val mode: WallpaperMode = WallpaperMode.AURA,
    val style: AuraStyle = AuraStyle.LIVING_GALLERY,
    val colorMode: AuraColorMode = AuraColorMode.ENDLESS_HARMONY,
    val speed: AuraMotionSpeed = AuraMotionSpeed.GENTLE,
    val pinnedPaletteIndex: Int = 0,
    val paletteShuffleSeed: Int = 0,
    val inheritSongPalette: Boolean = true,
    val freshOnUnlock: Boolean = true,
    val circadianComfort: Boolean = true,
    val tiltShimmer: Boolean = true,
    val chargingRipple: Boolean = true,
    val beatReactiveWeather: Boolean = true,
    val genreMatchedWorld: Boolean = true,
    val edgeHaloEnabled: Boolean = true,
    val smartNegativeSpaceLyrics: Boolean = true,
    val phoneticRomanization: Boolean = false,
    val beatHaptics: Boolean = false,
    val circadianWindDown: Boolean = true,
    val ambientSoundscape: Boolean = false
)

object AuraPreferences {
    const val PREFS_NAME = "beatwall_prefs"

    const val KEY_WALLPAPER_MODE = "aura_wallpaper_mode"
    const val KEY_AURA_STYLE = "aura_style"
    const val KEY_AURA_COLOR_MODE = "aura_color_mode"
    const val KEY_AURA_SPEED = "aura_motion_speed"
    const val KEY_AURA_PINNED_PALETTE = "aura_pinned_palette"
    const val KEY_AURA_SHUFFLE_SEED = "aura_shuffle_seed"
    const val KEY_AURA_INHERIT_SONG = "aura_inherit_song"
    const val KEY_AURA_FRESH_UNLOCK = "aura_fresh_unlock"
    const val KEY_AURA_CIRCADIAN = "aura_circadian_comfort"
    const val KEY_AURA_TILT = "aura_tilt_shimmer"
    const val KEY_AURA_CHARGING = "aura_charging_ripple"
    const val KEY_AURA_BEAT_WEATHER = "aura_beat_weather"
    const val KEY_AURA_GENRE_WORLD = "aura_genre_world"
    const val KEY_AURA_EDGE_HALO = "aura_edge_halo"
    const val KEY_AURA_NEG_SPACE_LYRICS = "aura_neg_space_lyrics"
    const val KEY_AURA_PHONETIC_ROMAN = "aura_phonetic_roman"
    const val KEY_AURA_BEAT_HAPTICS = "aura_beat_haptics"
    const val KEY_AURA_WINDDOWN = "aura_circadian_winddown"
    const val KEY_AURA_SOUNDSCAPE = "aura_ambient_soundscape"

    fun isAuraKey(key: String?): Boolean {
        if (key == null) return true
        return key.startsWith("aura_")
    }

    fun load(context: Context): AuraConfig {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AuraConfig(
            mode = WallpaperMode.fromId(p.getInt(KEY_WALLPAPER_MODE, WallpaperMode.AURA.id)),
            style = AuraStyle.fromId(p.getInt(KEY_AURA_STYLE, AuraStyle.LIVING_GALLERY.id)),
            colorMode = AuraColorMode.fromId(p.getInt(KEY_AURA_COLOR_MODE, AuraColorMode.ENDLESS_HARMONY.id)),
            speed = AuraMotionSpeed.fromId(p.getInt(KEY_AURA_SPEED, AuraMotionSpeed.GENTLE.id)),
            pinnedPaletteIndex = p.getInt(KEY_AURA_PINNED_PALETTE, 0),
            paletteShuffleSeed = p.getInt(KEY_AURA_SHUFFLE_SEED, 0),
            inheritSongPalette = p.getBoolean(KEY_AURA_INHERIT_SONG, true),
            freshOnUnlock = p.getBoolean(KEY_AURA_FRESH_UNLOCK, true),
            circadianComfort = p.getBoolean(KEY_AURA_CIRCADIAN, true),
            tiltShimmer = p.getBoolean(KEY_AURA_TILT, true),
            chargingRipple = p.getBoolean(KEY_AURA_CHARGING, true),
            beatReactiveWeather = p.getBoolean(KEY_AURA_BEAT_WEATHER, true),
            genreMatchedWorld = p.getBoolean(KEY_AURA_GENRE_WORLD, true),
            edgeHaloEnabled = p.getBoolean(KEY_AURA_EDGE_HALO, true),
            smartNegativeSpaceLyrics = p.getBoolean(KEY_AURA_NEG_SPACE_LYRICS, true),
            phoneticRomanization = p.getBoolean(KEY_AURA_PHONETIC_ROMAN, false),
            beatHaptics = p.getBoolean(KEY_AURA_BEAT_HAPTICS, false),
            circadianWindDown = p.getBoolean(KEY_AURA_WINDDOWN, true),
            ambientSoundscape = p.getBoolean(KEY_AURA_SOUNDSCAPE, false)
        )
    }

    fun setWallpaperMode(context: Context, mode: WallpaperMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_WALLPAPER_MODE, mode.id).apply()
    }



    fun setStyle(context: Context, style: AuraStyle) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_AURA_STYLE, style.id).apply()
    }

    fun setColorMode(context: Context, mode: AuraColorMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_AURA_COLOR_MODE, mode.id).apply()
    }

    fun setSpeed(context: Context, speed: AuraMotionSpeed) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_AURA_SPEED, speed.id).apply()
    }

    fun setPinnedPaletteIndex(context: Context, index: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_AURA_PINNED_PALETTE, index).apply()
    }

    fun bumpShuffleSeed(context: Context): Int {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val next = p.getInt(KEY_AURA_SHUFFLE_SEED, 0) + 1
        p.edit().putInt(KEY_AURA_SHUFFLE_SEED, next).apply()
        return next
    }

    fun setBool(context: Context, key: String, value: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(key, value).apply()
    }
}
