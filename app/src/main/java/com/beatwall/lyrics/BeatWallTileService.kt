package com.beatwall.lyrics

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * One-tap Quick Settings tile:
 * - In Luminous Aura mode: shuffles to a fresh vibrant color palette (or cycles curated palettes).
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
        if (cfg.mode == WallpaperMode.AURA) {
            if (cfg.colorMode == AuraColorMode.FIXED_PALETTE) {
                val nextIdx = (cfg.pinnedPaletteIndex + 1) % AuraPaletteEngine.curatedPalettes.size
                AuraPreferences.setPinnedPaletteIndex(applicationContext, nextIdx)
            } else {
                AuraPreferences.bumpShuffleSeed(applicationContext)
            }
        } else {
            val biomes = WorldBiome.values()
            val current = LocationStore.getPreviewDayOfYear(applicationContext)
            val next = when {
                current !in 1..biomes.size -> 1
                current < biomes.size -> current + 1
                else -> -1 // Back to Today (Live)
            }
            LocationStore.setPreviewDayOfYear(applicationContext, next)
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val cfg = AuraPreferences.load(applicationContext)
        tile.label = "BeatWall"
        tile.subtitle = if (cfg.mode == WallpaperMode.AURA) {
            when (cfg.colorMode) {
                AuraColorMode.FIXED_PALETTE -> AuraPaletteEngine.curatedAt(cfg.pinnedPaletteIndex).name
                AuraColorMode.CURATED_FLOW -> "Aura • Masterpieces"
                AuraColorMode.ENDLESS_HARMONY -> "Aura • Endless"
            }
        } else {
            val biomes = WorldBiome.values()
            val saved = LocationStore.getPreviewDayOfYear(applicationContext)
            if (saved in 1..biomes.size) biomes[saved - 1].title else "Today (Live)"
        }
        tile.state = Tile.STATE_ACTIVE
        tile.updateTile()
    }
}
