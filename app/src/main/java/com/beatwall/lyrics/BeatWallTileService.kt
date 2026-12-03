package com.beatwall.lyrics

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * One-tap Quick Settings tile:
 * - In Luminous Aura mode: gently shifts to a fresh vibrant color mood immediately.
 * - In Living Biomes mode: cycles through all 20 worlds and back to Today (Live).
 * Long-pressing the tile opens MainActivity via ACTION_QS_TILE_PREFERENCES.
 */
class BeatWallTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val cfg = AuraPreferences.load(applicationContext)
        if (cfg.mode == WallpaperMode.AURA || cfg.mode == WallpaperMode.COSMIC) {
            AuraPreferences.bumpShuffleSeed(applicationContext)
        } else {
            val biomes = WorldBiome.values()
            val current = LocationStore.getPreviewDayOfYear(applicationContext)
            val next = when {
                current !in 1..biomes.size -> 1
                current < biomes.size -> current + 1
                else -> -1
            }
            LocationStore.setPreviewDayOfYear(applicationContext, next)
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val cfg = AuraPreferences.load(applicationContext)
        tile.label = "BeatWall"
        tile.subtitle = when (cfg.mode) {
            WallpaperMode.AURA -> "Luminous Aura"
            WallpaperMode.COSMIC -> "Cosmic Loop"
            WallpaperMode.BIOMES -> {
                val biomes = WorldBiome.values()
                val saved = LocationStore.getPreviewDayOfYear(applicationContext)
                if (saved in 1..biomes.size) biomes[saved - 1].title else "Today (Live)"
            }
        }
        tile.state = Tile.STATE_ACTIVE
        tile.updateTile()
    }
}
