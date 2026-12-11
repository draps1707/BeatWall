package com.beatwall.lyrics

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.math.hypot
import kotlin.math.ln

/**
 * BeatWall v20.7 — Lightweight Real-Time Internal Audio Beat Reactor
 *
 * Reads Android's internal audio output mix via Visualizer(0) (never records microphone!).
 * - Zero background battery drain: only active while screen is awake, wallpaper is visible, and music is playing.
 * - Automatic Alexa / Cast fallback: if Visualizer sees silence for >1.5s while playing (e.g., Spotify Connect on Alexa)
 *   or if permission isn't granted, [liveMix] glides smoothly from 1.0 -> 0.0 into organic motion, and snaps smoothly
 *   back to 1.0 the instant local audio (phone speaker, earphones, Bluetooth headphones) resumes.
 */
class AudioBeatReactor(private val appContext: Context) {

    private var visualizer: Visualizer? = null
    private var attached = false
    private val fftBuf = ByteArray(256)

    // Raw target bands updated from Visualizer FFT
    @Volatile private var targetBass = 0f
    @Volatile private var targetMid = 0f
    @Volatile private var targetTreble = 0f
    @Volatile private var targetOverall = 0f
    private val targetBins24 = FloatArray(24)

    // Smoothed Bluetooth-friendly bands (read on render thread)
    var bass = 0f
        private set
    var mid = 0f
        private set
    var treble = 0f
        private set
    var overall = 0f
        private set
    val bins24 = FloatArray(24)

    /** 1.0 when real local audio is flowing (phone / earphones / Bluetooth), 0.0 when casting to Alexa or no permission. */
    var liveMix = 0f
        private set

    @Volatile private var lastNonZeroAudioMs = 0L
    private var lastSampleAtMs = 0L

    fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun setActive(shouldRun: Boolean) {
        if (!shouldRun || !hasAudioPermission()) {
            release()
            return
        }
        if (attached && visualizer != null) return
        try {
            val v = Visualizer(0)
            val range = Visualizer.getCaptureSizeRange()
            val desiredSize = 256.coerceIn(range[0], range[1])
            v.captureSize = desiredSize
            v.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            v.enabled = true
            visualizer = v
            attached = true
        } catch (_: Throwable) {
            release()
        }
    }

    fun release() {
        attached = false
        val v = visualizer
        visualizer = null
        if (v != null) {
            try { v.enabled = false } catch (_: Throwable) {}
            try { v.release() } catch (_: Throwable) {}
        }
        targetBass = 0f
        targetMid = 0f
        targetTreble = 0f
        targetOverall = 0f
        for (i in targetBins24.indices) targetBins24[i] = 0f
    }

    /**
     * Samples the internal FFT at ~30 Hz (lightweight, zero allocations) and smoothly interpolates
     * bands on every render frame for silky 60/120 Hz visuals.
     */
    fun step(dtSec: Float, isPlaying: Boolean) {
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        val nowMs = SystemClock.elapsedRealtime()

        if (isPlaying && attached && visualizer != null) {
            // Poll FFT at most ~32 times/sec (~31 ms gap) to keep CPU usage near zero
            if (nowMs - lastSampleAtMs >= 30L) {
                lastSampleAtMs = nowMs
                sampleFftLocked(nowMs)
            }
        } else {
            targetBass = 0f
            targetMid = 0f
            targetTreble = 0f
            targetOverall = 0f
            for (i in targetBins24.indices) targetBins24[i] = 0f
        }

        // Auto-Alexa / Cast detector: if silence persists > 1.6s while playing, glide smoothly to organic mode
        val audioAlive = isPlaying && attached && (nowMs - lastNonZeroAudioMs) < 1600L
        val targetLive = if (audioAlive) 1f else 0f
        val liveRate = if (targetLive > liveMix) 5.5f else 1.8f
        liveMix += (targetLive - liveMix) * (1f - kotlin.math.exp(-dt * liveRate))
        if (liveMix < 0.005f && targetLive == 0f) liveMix = 0f

        // Fast-attack, lush-decay smoothing (Bluetooth-friendly: feels organic, never jittery)
        fun smoothBand(cur: Float, tgt: Float): Float {
            val rate = if (tgt > cur) 14f else 6.5f
            return cur + (tgt - cur) * (1f - kotlin.math.exp(-dt * rate))
        }

        bass = smoothBand(bass, targetBass)
        mid = smoothBand(mid, targetMid)
        treble = smoothBand(treble, targetTreble)
        overall = smoothBand(overall, targetOverall)

        val binBlendUp = 1f - kotlin.math.exp(-dt * 15f)
        val binBlendDown = 1f - kotlin.math.exp(-dt * 7.5f)
        for (i in 0 until 24) {
            val t = targetBins24[i]
            val k = if (t > bins24[i]) binBlendUp else binBlendDown
            bins24[i] += (t - bins24[i]) * k
        }
    }


    private fun sampleFftLocked(nowMs: Long) {
        val v = visualizer ?: return
        try {
            val status = v.getFft(fftBuf)
            if (status != Visualizer.SUCCESS) return

            // fftBuf has N/2 complex pairs (128 bins for 256-point FFT).
            // Pair 0 = DC, pair k = (real=fftBuf[2k], imag=fftBuf[2k+1])
            val maxPairs = (fftBuf.size / 2).coerceAtLeast(32)
            var bSum = 0f
            var bCnt = 0
            var mSum = 0f
            var mCnt = 0
            var tSum = 0f
            var tCnt = 0
            var rawEnergy = 0f

            for (k in 1 until minOf(maxPairs, 96)) {
                val re = fftBuf[2 * k].toFloat()
                val im = fftBuf[2 * k + 1].toFloat()
                val mag = hypot(re, im)
                rawEnergy += mag
                // Log-compressed perceptual amplitude (0..1)
                val norm = (ln(1f + mag * 0.45f) / 3.9f).coerceIn(0f, 1f)
                when {
                    k in 1..4 -> { bSum += norm; bCnt++ }      // ~40-260 Hz (Tabla bayan, bass, cello)
                    k in 5..24 -> { mSum += norm; mCnt++ }     // ~260-2000 Hz (Vocals, piano, bansuri, strings)
                    else -> { tSum += norm; tCnt++ }           // ~2000-8000 Hz (Sitar shimmer, violin, cymbals)
                }
            }

            if (rawEnergy > 6f) {
                lastNonZeroAudioMs = nowMs
            }

            val bVal = if (bCnt > 0) (bSum / bCnt).coerceIn(0f, 1f) else 0f
            val mVal = if (mCnt > 0) (mSum / mCnt).coerceIn(0f, 1f) else 0f
            val tVal = if (tCnt > 0) (tSum / tCnt).coerceIn(0f, 1f) else 0f
            targetBass = bVal
            targetMid = mVal
            targetTreble = tVal
            targetOverall = (bVal * 0.42f + mVal * 0.38f + tVal * 0.20f).coerceIn(0f, 1f)

            // Map 24 symmetric log-spaced spectrum bins (mirroring center out for lush balanced visualizer)
            for (i in 0 until 12) {
                val kStart = (1 + (i * i) / 2).coerceIn(1, maxPairs - 2)
                val kEnd = (kStart + 1 + i / 3).coerceIn(kStart + 1, maxPairs - 1)
                var sum = 0f
                var cnt = 0
                for (k in kStart until kEnd) {
                    val mag = hypot(fftBuf[2 * k].toFloat(), fftBuf[2 * k + 1].toFloat())
                    sum += (ln(1f + mag * 0.48f) / 3.85f).coerceIn(0f, 1f)
                    cnt++
                }
                val vBin = if (cnt > 0) (sum / cnt).coerceIn(0f, 1f) else 0f
                // Mirror around center so bass sits in the rich middle and highs shimmer toward the edges
                targetBins24[11 - i] = vBin
                targetBins24[12 + i] = vBin
            }
        } catch (_: Throwable) {
            release()
        }
    }
}
