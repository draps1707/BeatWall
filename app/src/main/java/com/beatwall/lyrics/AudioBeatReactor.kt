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
 * BeatWall v20.8 — Lightweight Real-Time Internal Audio Beat Reactor
 *
 * Reads Android's internal audio output mix via Visualizer(0) (never records microphone!).
 * - Zero background battery drain: only active while screen is awake, wallpaper is visible, and music is playing.
 * - Automatic Alexa / Cast fallback: if Visualizer sees silence for >1.6s while playing (e.g., Spotify Connect on Alexa)
 *   or if permission isn't granted, [liveMix] glides smoothly from 1.0 -> 0.0 into organic motion, and snaps smoothly
 *   back to 1.0 the instant local audio (phone speaker, earphones, Bluetooth headphones) resumes.
 * - v20.8: Adds [chorusIntensity] (smooth chorus/drop energy detector) and [beatHit] (snappy drum/tabla transient pulse).
 */
class AudioBeatReactor(private val appContext: Context) {

    private var visualizer: Visualizer? = null
    private var attached = false
    private val fftBuf = ByteArray(256)
    private val waveBuf = ByteArray(256)
    private var rollingPeak = 28f

    @Volatile private var targetBass = 0f
    @Volatile private var targetMid = 0f
    @Volatile private var targetTreble = 0f
    @Volatile private var targetOverall = 0f
    private val targetBins24 = FloatArray(24)

    var bass = 0f
        private set
    var mid = 0f
        private set
    var treble = 0f
        private set
    var overall = 0f
        private set
    val bins24 = FloatArray(24)

    /** 0..1 smooth chorus/drop bloom detector (high during loud choruses/drops, low during intimate verses). */
    var chorusIntensity = 0f
        private set

    /** 0..1 crisp drum / tabla hit transient (peaks sharply on kick/tabla strikes, decays over ~170ms). */
    var beatHit = 0f
        private set

    private var baselineOverall = 0.22f
    private var baselineBass = 0.18f
    private var prevSampleBass = 0f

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
            v.scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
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

    fun step(dtSec: Float, isPlaying: Boolean) {
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        val nowMs = SystemClock.elapsedRealtime()

        if (isPlaying && attached && visualizer != null) {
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

        val audioAlive = isPlaying && attached && (nowMs - lastNonZeroAudioMs) < 1600L
        val targetLive = if (audioAlive) 1f else 0f
        val liveRate = if (targetLive > liveMix) 5.5f else 1.8f
        liveMix += (targetLive - liveMix) * (1f - kotlin.math.exp(-dt * liveRate))
        if (liveMix < 0.005f && targetLive == 0f) liveMix = 0f

        fun smoothBand(cur: Float, tgt: Float): Float {
            val rate = if (tgt > cur) 14f else 6.5f
            return cur + (tgt - cur) * (1f - kotlin.math.exp(-dt * rate))
        }

        bass = smoothBand(bass, targetBass)
        mid = smoothBand(mid, targetMid)
        treble = smoothBand(treble, targetTreble)
        overall = smoothBand(overall, targetOverall)

        // Adaptive baselines (~3.0s for chorus detection, ~0.65s for kick/dhol/tabla transient detection)
        baselineOverall += (overall - baselineOverall) * (1f - kotlin.math.exp(-dt * 0.35f))
        baselineBass += (bass - baselineBass) * (1f - kotlin.math.exp(-dt * 1.6f))

        // Chorus / drop bloom: rises clearly when loudness surges above the song's rolling average
        val deltaLoud = (overall - baselineOverall).coerceAtLeast(0f)
        val targetChorus = ((deltaLoud * 5.2f) + ((overall - 0.35f).coerceAtLeast(0f) * 1.65f)).coerceIn(0f, 1f)
        val chorusRate = if (targetChorus > chorusIntensity) 3.2f else 1.1f
        chorusIntensity += (targetChorus - chorusIntensity) * (1f - kotlin.math.exp(-dt * chorusRate))

        // Crisp drum / dhol / tabla kick transient detector
        val bassJump = ((bass - baselineBass - 0.025f).coerceAtLeast(0f) * 5.2f)
        if (bassJump > beatHit) {
            beatHit = bassJump.coerceIn(0f, 1f)
        } else {
            beatHit *= kotlin.math.exp(-dt * 6.8f)
            if (beatHit < 0.01f) beatHit = 0f
        }

        val binBlendUp = 1f - kotlin.math.exp(-dt * 24f)
        val binBlendDown = 1f - kotlin.math.exp(-dt * 9.5f)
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

            // Backup waveform RMS check so low-volume earphones & Bluetooth codecs stay responsive
            var wavePeak = 0f
            if (v.getWaveForm(waveBuf) == Visualizer.SUCCESS) {
                var sumSq = 0f
                for (i in waveBuf.indices) {
                    val s = ((waveBuf[i].toInt() and 0xFF) - 128) / 128f
                    sumSq += s * s
                }
                wavePeak = kotlin.math.sqrt(sumSq / waveBuf.size).coerceIn(0f, 1f)
            }

            val maxPairs = (fftBuf.size / 2).coerceAtLeast(32)
            var framePeak = 0f
            var rawEnergy = 0f
            for (k in 1 until minOf(maxPairs, 64)) {
                val mag = hypot(fftBuf[2 * k].toFloat(), fftBuf[2 * k + 1].toFloat())
                rawEnergy += mag
                if (mag > framePeak) framePeak = mag
            }

            if (rawEnergy > 2.5f || wavePeak > 0.015f) {
                lastNonZeroAudioMs = nowMs
            }

            // Automatic 4-second rolling gain calibration: works cleanly at 25% night earphone volume OR 80% speaker!
            val peakTarget = framePeak.coerceIn(6f, 120f)
            rollingPeak = if (peakTarget > rollingPeak) {
                rollingPeak + (peakTarget - rollingPeak) * 0.25f
            } else {
                rollingPeak + (peakTarget - rollingPeak) * 0.025f
            }
            val refGain = rollingPeak.coerceAtLeast(7f)

            var bSum = 0f
            var bCnt = 0
            var mSum = 0f
            var mCnt = 0
            var tSum = 0f
            var tCnt = 0

            for (k in 1 until minOf(maxPairs, 96)) {
                val mag = hypot(fftBuf[2 * k].toFloat(), fftBuf[2 * k + 1].toFloat())
                val norm = (mag / refGain).coerceIn(0f, 1.25f)
                val punch = (norm * norm * 1.12f).coerceIn(0f, 1f)
                when {
                    k in 1..4 -> { bSum += punch; bCnt++ }
                    k in 5..24 -> { mSum += punch; mCnt++ }
                    else -> { tSum += punch; tCnt++ }
                }
            }

            val bVal = maxOf(
                if (bCnt > 0) (bSum / bCnt).coerceIn(0f, 1f) else 0f,
                (wavePeak * 1.35f).coerceIn(0f, 0.85f)
            )
            val mVal = if (mCnt > 0) (mSum / mCnt).coerceIn(0f, 1f) else 0f
            val tVal = if (tCnt > 0) (tSum / tCnt).coerceIn(0f, 1f) else 0f
            val fastKick = ((bVal - prevSampleBass - 0.045f).coerceAtLeast(0f) * 4.8f).coerceIn(0f, 1f)
            if (fastKick > beatHit) beatHit = fastKick
            prevSampleBass = bVal

            targetBass = bVal
            targetMid = mVal
            targetTreble = tVal
            targetOverall = (bVal * 0.44f + mVal * 0.38f + tVal * 0.18f).coerceIn(0f, 1f)

            for (i in 0 until 12) {
                val kStart = (1 + (i * i) / 2).coerceIn(1, maxPairs - 2)
                val kEnd = (kStart + 1 + i / 3).coerceIn(kStart + 1, maxPairs - 1)
                var peak = 0f
                for (k in kStart until kEnd) {
                    val mag = hypot(fftBuf[2 * k].toFloat(), fftBuf[2 * k + 1].toFloat())
                    val norm = (mag / refGain).coerceIn(0f, 1.25f)
                    val shaped = (norm * norm * 1.15f).coerceIn(0f, 1f)
                    if (shaped > peak) peak = shaped
                }
                targetBins24[11 - i] = peak
                targetBins24[12 + i] = peak
            }
        } catch (_: Throwable) {
            release()
        }
    }
}
