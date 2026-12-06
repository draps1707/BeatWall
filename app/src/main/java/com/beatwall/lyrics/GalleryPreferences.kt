package com.beatwall.lyrics

import android.content.Context

data class GalleryConfig(
    val unsplashKey: String = "",
    val nasaKey: String = "",
    val pixabayKey: String = "",
    val srcBing: Boolean = true,
    val srcSpotlight: Boolean = true,
    val srcWallhaven: Boolean = true,
    val srcUnsplash: Boolean = true,
    val srcNasa: Boolean = true,
    val srcPixabay: Boolean = true,
    val nightDarkMode: Boolean = true
)

object GalleryPreferences {
    private const val PREFS_NAME = "beatwall_prefs"

    const val KEY_UNSPLASH = "gallery_key_unsplash"
    const val KEY_NASA = "gallery_key_nasa"
    const val KEY_PIXABAY = "gallery_key_pixabay"

    const val KEY_SRC_BING = "gallery_src_bing"
    const val KEY_SRC_SPOTLIGHT = "gallery_src_spotlight"
    const val KEY_SRC_WALLHAVEN = "gallery_src_wallhaven"
    const val KEY_SRC_UNSPLASH = "gallery_src_unsplash"
    const val KEY_SRC_NASA = "gallery_src_nasa"
    const val KEY_SRC_PIXABAY = "gallery_src_pixabay"
    const val KEY_NIGHT_DARK = "gallery_night_dark"

    fun load(context: Context): GalleryConfig {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return GalleryConfig(
            unsplashKey = p.getString(KEY_UNSPLASH, "")?.trim() ?: "",
            nasaKey = p.getString(KEY_NASA, "")?.trim() ?: "",
            pixabayKey = p.getString(KEY_PIXABAY, "")?.trim() ?: "",
            srcBing = p.getBoolean(KEY_SRC_BING, true),
            srcSpotlight = p.getBoolean(KEY_SRC_SPOTLIGHT, true),
            srcWallhaven = p.getBoolean(KEY_SRC_WALLHAVEN, true),
            srcUnsplash = p.getBoolean(KEY_SRC_UNSPLASH, true),
            srcNasa = p.getBoolean(KEY_SRC_NASA, true),
            srcPixabay = p.getBoolean(KEY_SRC_PIXABAY, true),
            nightDarkMode = p.getBoolean(KEY_NIGHT_DARK, true)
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
}
