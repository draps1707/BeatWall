package com.beatwall.lyrics

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.sin
import kotlin.random.Random

/**
 * BeatWall v26.6 — Ultra-Light Procedural Ambient Soundscape Engine
 *
 * Plays an ultra-quiet pink-noise rain & night-wind layer ONLY when:
 * - User enabled Ambient Soundscapes
 * - Headphones / Galaxy Buds are connected
 * - Wallpaper is visible & screen is interactive
 * - No music or call is active
 * Automatically stops & releases AudioTrack the instant music starts or screen turns off.
 */
object AmbientSoundscapeEngine {

    @Volatile private var running = false
    @Volatile private var workerThread: Thread? = null
    @Volatile private var audioTrack: AudioTrack? = null

    fun syncState(context: Context, enabled: Boolean, visible: Boolean, musicPlaying: Boolean) {
        val appCtx = context.applicationContext
        val externalBlocked = if (running) {
            isExternalMediaOrCallActiveWhileRunning(appCtx)
        } else {
            isAnyMusicOrCallActive(appCtx)
        }
        val shouldPlay = enabled && visible && !musicPlaying && isHeadsetConnected(appCtx) && !externalBlocked
        if (shouldPlay && !running) {
            start(appCtx)
        } else if (!shouldPlay && running) {
            stop()
        }
    }

    fun stop() {
        running = false
        val t = workerThread
        workerThread = null
        try { t?.interrupt() } catch (_: Throwable) {}
        val at = audioTrack
        audioTrack = null
        if (at != null) {
            try {
                at.pause()
                at.flush()
                at.release()
            } catch (_: Throwable) {}
        }
    }

    private fun isHeadsetConnected(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { d ->
                d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    d.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    d.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    d.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isCallActive(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true
        return try {
            am.mode == AudioManager.MODE_IN_CALL ||
                am.mode == AudioManager.MODE_IN_COMMUNICATION ||
                am.mode == AudioManager.MODE_RINGTONE
        } catch (_: Throwable) {
            true
        }
    }

    private fun isAnyMusicOrCallActive(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true
        return try {
            am.isMusicActive || isCallActive(context)
        } catch (_: Throwable) {
            true
        }
    }

    /** While our own AudioTrack is running on USAGE_MEDIA, am.isMusicActive is always true; check calls + MediaSessionTracker instead. */
    private fun isExternalMediaOrCallActiveWhileRunning(context: Context): Boolean {
        if (isCallActive(context)) return true
        return try {
            MediaSessionTracker.getInstance(context).getCurrentState()?.isPlaying == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun start(appCtx: Context) {
        if (running) return
        running = true
        workerThread = thread(name = "BeatWallSoundscape", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            val sampleRate = 22050
            val bufSamples = 2048
            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufSamples * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (_: Throwable) {
                running = false
                return@thread
            }

            audioTrack = track
            val pcm = ShortArray(bufSamples)
            var b0 = 0f; var b1 = 0f; var b2 = 0f
            var phase = 0.0
            try {
                track.play()
                var chunksSinceCheck = 0
                while (running && !Thread.currentThread().isInterrupted) {
                    if (++chunksSinceCheck >= 10) {
                        chunksSinceCheck = 0
                        if (!isHeadsetConnected(appCtx) || isExternalMediaOrCallActiveWhileRunning(appCtx)) break
                    }
                    for (i in 0 until bufSamples) {
                        val white = (Random.nextFloat() * 2f - 1f) * 0.22f
                        b0 = 0.99765f * b0 + white * 0.0990460f
                        b1 = 0.96300f * b1 + white * 0.2965164f
                        b2 = 0.57000f * b2 + white * 1.0526913f
                        val pink = (b0 + b1 + b2 + white * 0.1848f) * 0.055f
                        // Gentle breeze swell (~0.12 Hz)
                        phase += (2.0 * Math.PI * 0.12) / sampleRate
                        val swell = (0.78 + 0.22 * sin(phase)).toFloat()
                        val sample = (pink * swell * 32767f).toInt().coerceIn(-6500, 6500)
                        pcm[i] = sample.toShort()
                    }
                    track.write(pcm, 0, bufSamples)
                }
            } catch (_: Throwable) {
            } finally {
                running = false
                try {
                    track.pause()
                    track.flush()
                    track.release()
                } catch (_: Throwable) {}
                if (audioTrack === track) audioTrack = null
            }
        }
    }
}
