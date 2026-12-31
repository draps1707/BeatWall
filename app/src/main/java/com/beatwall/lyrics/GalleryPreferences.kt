package com.beatwall.lyrics

import android.content.Context

enum class WeatherPlacement(val id: Int, val label: String) {
    LOCK_AND_HOME(0, "Lock & Home"),
    LOCK_ONLY(1, "Lock Only"),
    OFF(2, "Off");

    companion object {
        fun fromId(id: Int): WeatherPlacement = values().firstOrNull { it.id == id } ?: LOCK_AND_HOME
    }
}

enum class WeatherIntensity(val id: Int, val label: String, val scale: Float) {
    SUBTLE(0, "Subtle", 0.62f),
    NORMAL(1, "Normal", 1.00f),
    VIVID(2, "Vivid", 1.42f);

    companion object {
        fun fromId(id: Int): WeatherIntensity = values().firstOrNull { it.id == id } ?: NORMAL
    }
}

enum class LyricScriptPref(val id: Int, val label: String) {
    AUTO(0, "Auto"),
    ROMANIZED(1, "Hinglish"),
    NATIVE(2, "Hindi / Native");

    companion object {
        fun fromId(id: Int): LyricScriptPref = values().firstOrNull { it.id == id } ?: AUTO
    }
}

enum class AmbientAtmosphere(val id: Int, val label: String) {
    LIVE(0, "Live (Auto)"),
    MORNING_SUN(1, "Morning Sun"),
    GOLDEN_HOUR(2, "Golden Hour"),
    BLUE_HOUR(3, "Blue Hour"),
    CLEAR_NIGHT(4, "Starlit Night"),
    CLOUDY(5, "Cloudy"),
    FOG(6, "Fog & Mist"),
    DRIZZLE(7, "Light Drizzle"),
    HEAVY_RAIN(8, "Monsoon Rain"),
    STORM(9, "Thunderstorm"),
    SNOW(10, "Snowfall"),
    SPRING_PETALS(11, "Spring Petals"),
    AUTUMN_LEAVES(12, "Autumn Leaves"),
    CLEAR_AFTERNOON(13, "Breezy Afternoon");

    companion object {
        fun fromId(id: Int): AmbientAtmosphere = values().firstOrNull { it.id == id } ?: LIVE
    }
}

data class GalleryConfig(
    val unsplashKey: String = "",
    val nasaKey: String = "",
    val pixabayKey: String = "",
    val srcBing: Boolean = true,
    val srcSpotlight: Boolean = true,
    val srcWikimedia: Boolean = true,
    val srcUnsplash: Boolean = true,
    val srcNasa: Boolean = true,
    val srcPixabay: Boolean = true,
    val srcEarthView: Boolean = true,
    val srcRedditPhoto: Boolean = true,
    val srcEsaWebb: Boolean = true,
    val srcMuseums: Boolean = true,
    val srcSmithsonian: Boolean = true,
    val nightDarkMode: Boolean = true,
    val weatherPlacement: WeatherPlacement = WeatherPlacement.LOCK_AND_HOME,
    val weatherIntensity: WeatherIntensity = WeatherIntensity.NORMAL,
    val weatherPreview: AmbientAtmosphere = AmbientAtmosphere.LIVE
)

object GalleryPreferences {
    private const val PREFS_NAME = "beatwall_prefs"

    const val KEY_UNSPLASH = "gallery_key_unsplash"
    const val KEY_NASA = "gallery_key_nasa"
    const val KEY_PIXABAY = "gallery_key_pixabay"

    const val KEY_SRC_BING = "gallery_src_bing"
    const val KEY_SRC_SPOTLIGHT = "gallery_src_spotlight"
    const val KEY_SRC_WIKIMEDIA = "gallery_src_wikimedia"
    const val KEY_SRC_UNSPLASH = "gallery_src_unsplash"
    const val KEY_SRC_NASA = "gallery_src_nasa"
    const val KEY_SRC_PIXABAY = "gallery_src_pixabay"
    const val KEY_SRC_EARTHVIEW = "gallery_src_earthview"
    const val KEY_SRC_REDDIT = "gallery_src_reddit"
    const val KEY_SRC_ESA = "gallery_src_esa"
    const val KEY_SRC_MUSEUMS = "gallery_src_museums"
    const val KEY_SRC_SMITHSONIAN = "gallery_src_smithsonian"
    const val KEY_NIGHT_DARK = "gallery_night_dark"

    const val KEY_WEATHER_PLACEMENT = "gallery_weather_placement"
    const val KEY_WEATHER_INTENSITY = "gallery_weather_intensity"
    const val KEY_WEATHER_PREVIEW = "gallery_weather_preview"
    const val KEY_LYRICS_OFFSET_MS = "lyrics_sync_offset_ms"
    const val KEY_LYRIC_SCRIPT = "lyrics_script_pref"
    const val KEY_SMART_SENSE = "s23_smart_sense_enabled"

    fun isGalleryWeatherKey(key: String?): Boolean {
        return key == KEY_WEATHER_PLACEMENT || key == KEY_WEATHER_INTENSITY || key == KEY_WEATHER_PREVIEW
    }

    fun isLyricsKey(key: String?): Boolean {
        return key == KEY_LYRICS_OFFSET_MS || key == KEY_LYRIC_SCRIPT || key == KEY_SMART_SENSE
    }

    fun getLyricsOffsetMs(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_LYRICS_OFFSET_MS, 0)
            .coerceIn(-2000, 2000)
    }

    fun setLyricsOffsetMs(context: Context, offsetMs: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_LYRICS_OFFSET_MS, offsetMs.coerceIn(-2000, 2000))
            .apply()
    }

    fun getLyricScriptPref(context: Context): LyricScriptPref {
        val id = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_LYRIC_SCRIPT, LyricScriptPref.AUTO.id)
        return LyricScriptPref.fromId(id)
    }

    fun getSmartSenseEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SMART_SENSE, true)
    }

    fun setSmartSenseEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SMART_SENSE, enabled)
            .apply()
    }

    fun setLyricScriptPref(context: Context, pref: LyricScriptPref) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_LYRIC_SCRIPT, pref.id)
            .apply()
    }

    fun load(context: Context): GalleryConfig {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return GalleryConfig(
            unsplashKey = p.getString(KEY_UNSPLASH, "")?.trim() ?: "",
            nasaKey = p.getString(KEY_NASA, "")?.trim() ?: "",
            pixabayKey = p.getString(KEY_PIXABAY, "")?.trim() ?: "",
            srcBing = p.getBoolean(KEY_SRC_BING, true),
            srcSpotlight = p.getBoolean(KEY_SRC_SPOTLIGHT, true),
            srcWikimedia = p.getBoolean(KEY_SRC_WIKIMEDIA, true),
            srcUnsplash = p.getBoolean(KEY_SRC_UNSPLASH, true),
            srcNasa = p.getBoolean(KEY_SRC_NASA, true),
            srcPixabay = p.getBoolean(KEY_SRC_PIXABAY, true),
            srcEarthView = p.getBoolean(KEY_SRC_EARTHVIEW, true),
            srcRedditPhoto = p.getBoolean(KEY_SRC_REDDIT, true),
            srcEsaWebb = p.getBoolean(KEY_SRC_ESA, true),
            srcMuseums = p.getBoolean(KEY_SRC_MUSEUMS, true),
            srcSmithsonian = p.getBoolean(KEY_SRC_SMITHSONIAN, true),
            nightDarkMode = p.getBoolean(KEY_NIGHT_DARK, true),
            weatherPlacement = WeatherPlacement.fromId(p.getInt(KEY_WEATHER_PLACEMENT, WeatherPlacement.LOCK_AND_HOME.id)),
            weatherIntensity = WeatherIntensity.fromId(p.getInt(KEY_WEATHER_INTENSITY, WeatherIntensity.NORMAL.id)),
            weatherPreview = AmbientAtmosphere.fromId(p.getInt(KEY_WEATHER_PREVIEW, AmbientAtmosphere.LIVE.id))
        )
    }

    fun saveKeys(context: Context, unsplash: String, nasa: String, pixabay: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_UNSPLASH, unsplash.trim())
            .putString(KEY_NASA, nasa.trim())
            .putString(KEY_PIXABAY, pixabay.trim())
            .apply()
    }

    fun setBool(context: Context, key: String, value: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(key, value)
            .apply()
    }

    fun setInt(context: Context, key: String, value: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(key, value)
            .apply()
    }
}
