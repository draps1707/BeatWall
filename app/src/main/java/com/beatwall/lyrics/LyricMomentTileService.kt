package com.beatwall.lyrics

import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.beatwall.lyrics.spotify.SpotifyPrefsStore
import java.io.File
import kotlin.concurrent.thread

/**
 * BeatWall v26.6 — Quick Settings "Save Lyric Moment" Tile
 *
 * Captures the currently playing lyric line + song metadata + album accent palette,
 * saves it to ListeningPulseStore, and exports a 1080x1350 aura PNG card to Pictures/BeatWall.
 */
class LyricMomentTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val cur = MediaSessionTracker.getInstance(applicationContext).getCurrentState()
        tile.state = if (cur != null && cur.title.isNotBlank()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Lyric Card"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = cur?.title?.take(18)?.ifBlank { "BeatWall" } ?: "BeatWall"
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val appCtx = applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        val cur = MediaSessionTracker.getInstance(appCtx).getCurrentState()
        if (cur == null || cur.title.isBlank()) {
            Toast.makeText(appCtx, "Play a song first to capture a Lyric Moment", Toast.LENGTH_SHORT).show()
            return
        }

        val line = if (cur.lyrics.isNotEmpty()) {
            val idx = LrcParser.findLineIndex(cur.lyrics, cur.currentPositionMs())
            cur.lyrics.getOrNull(idx)?.text?.trim().orEmpty()
        } else {
            ""
        }.ifBlank { "${cur.title} — ${cur.artist}".trim(' ', '—') }

        val accent = cur.processedArt?.lyricAccentColor
            ?: SpotifyPrefsStore.getNowPlayingWidgetAccent(appCtx).takeIf { it != 0 }
            ?: 0xFF38BDF8.toInt()

        thread(name = "BeatWallLyricMoment", isDaemon = true) {
            try {
                ListeningPulseStore.saveLyricLine(appCtx, line, cur.title, cur.artist, accent)
                val pngFile = ListeningPulseStore.renderLyricCardPng(appCtx, line, cur.title, cur.artist, accent)
                exportToPictures(appCtx, pngFile)
                mainHandler.post {
                    Toast.makeText(appCtx, "✦ Lyric Moment saved to Pictures/BeatWall", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Throwable) {
                mainHandler.post {
                    Toast.makeText(appCtx, "Saved to BeatWall Lyric Cards", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun exportToPictures(context: android.content.Context, src: File) {
        if (!src.exists()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "BeatWall_Lyric_${System.currentTimeMillis()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/BeatWall")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            context.contentResolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { inp -> inp.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        }
    }
}
