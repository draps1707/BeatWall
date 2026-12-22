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
 * BeatWall v22.2 — Thermal-Safe Real-Time Internal Audio Beat & Pitch Reactor
 *
 * - Uses Visualizer(0) with SCALING_MODE_NORMALIZED + 512-bin FFT so low/medium volume
 *   on speakers and Galaxy Buds stays vivid and punchy.
 * - 5-second attach backoff eliminates audioserver IPC storms if Visualizer is unavailable.
 * - Extracts live dominant melodic pitch -> Indian Swara index (0..11) + octave + Western staff height.
 */
class AudioBeatReactor(private val appContext: Context) {

    private var visualizer: Visualizer? = null
    private var attached = false
    private var lastAttachFailMs = 0L
    private var fftBuf = ByteArray(512)
    private var waveBuf = ByteArray(512)
    private var magsBuf = FloatArray(128)
    private var captureSize = 512
    private var sampleRateHz = 44100f
    private var rollingPeak = 24f

    @Volatile private var targetBass = 0f
    @Volatile private var targetMid = 0f
    @Volatile private var targetTreble = 0f
    @Volatile private var targetOverall = 0f
    private val targetBins24 = FloatArray(24)

    val isAttached: Boolean
        get() = attached && visualizer != null

    fun canRetryAttach(nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        return !isAttached && (nowMs - lastAttachFailMs >= ATTACH_RETRY_BACKOFF_MS)
    }

    var bass = 0f
        private set
    var mid = 0f
        private set
    var treble = 0f
        private set
    var overall = 0f
        private set
    val bins24 = FloatArray(24)

    /** 0..1 smooth chorus/drop bloom detector. */
    var chorusIntensity = 0f
        private set

    /** 0..1 crisp drum / tabla / kick transient. */
    var beatHit = 0f
        private set

    /** Live melodic pitch outputs for Swaralipi & Western 5-Line Staff (0..1 normalized, 0..11 chromatic swara). */
    var dominantPitchNorm = 0.45f
        private set
    var dominantSwaraIndex = 0
        private set
    var dominantOctave = 1 // 0 = mandra (low), 1 = madhya (mid), 2 = taar (high)
        private set
    var noteOnset = 0f
        private set

    private var lastPitchSwara = -1
    private var prevMidForOnset = 0f
    private var baselineOverall = 0.22f
    private var baselineBass = 0.18f
    private var prevSampleBass = 0f

    /** 1.0 when real local audio is flowing, 0.0 when casting to Alexa or no permission. */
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
        if (!shouldRun) {
            if (attached || visualizer != null) release()
            return
        }
        if (attached && visualizer != null) return
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastAttachFailMs < ATTACH_RETRY_BACKOFF_MS) return
        if (!hasAudioPermission()) {
            lastAttachFailMs = nowMs
            return
        }
        var v: Visualizer? = null
        try {
            v = Visualizer(0)
            val range = Visualizer.getCaptureSizeRange()
            val desiredSize = 512.coerceIn(range[0], range[1])
            v.captureSize = desiredSize
            v.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            v.enabled = true
            captureSize = desiredSize
            if (fftBuf.size != desiredSize) fftBuf = ByteArray(desiredSize)
            if (waveBuf.size != desiredSize) waveBuf = ByteArray(desiredSize)
            val sr = try { v.samplingRate } catch (_: Throwable) { 44100_000 }
            sampleRateHz = if (sr > 100_000) (sr / 1000f) else sr.toFloat().coerceIn(8000f, 96000f)
            visualizer = v
            attached = true
        } catch (_: Throwable) {
            lastAttachFailMs = nowMs
            try { v?.enabled = false } catch (_: Throwable) {}
            try { v?.release() } catch (_: Throwable) {}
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
        bass = 0f
        mid = 0f
        treble = 0f
        overall = 0f
        for (i in bins24.indices) bins24[i] = 0f
        rollingPeak = 24f
        baselineOverall = 0.22f
        baselineBass = 0.18f
        prevSampleBass = 0f
        prevMidForOnset = 0f
        beatHit = 0f
        noteOnset = 0f
        chorusIntensity = 0f
        lastPitchSwara = -1
        liveMix = 0f
        lastNonZeroAudioMs = 0L
        lastSampleAtMs = 0L
    }

    fun step(dtSec: Float, isPlaying: Boolean) {
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        val nowMs = SystemClock.elapsedRealtime()

        if (isPlaying && attached && visualizer != null) {
            if (nowMs - lastSampleAtMs >= 32L) {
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

        val audioAlive = isPlaying && attached && (nowMs - lastNonZeroAudioMs) < 1800L
        val targetLive = if (audioAlive) 1f else 0f
        val liveRate = if (targetLive > liveMix) 5.5f else 1.8f
        liveMix += (targetLive - liveMix) * (1f - kotlin.math.exp(-dt * liveRate))
        if (liveMix < 0.005f && targetLive == 0f) liveMix = 0f

        fun smoothBand(cur: Float, tgt: Float): Float {
            val rate = if (tgt > cur) 16f else 6.8f
            return cur + (tgt - cur) * (1f - kotlin.math.exp(-dt * rate))
        }

        bass = smoothBand(bass, targetBass)
        mid = smoothBand(mid, targetMid)
        treble = smoothBand(treble, targetTreble)
        overall = smoothBand(overall, targetOverall)

        baselineOverall += (overall - baselineOverall) * (1f - kotlin.math.exp(-dt * 0.35f))
        baselineBass += (bass - baselineBass) * (1f - kotlin.math.exp(-dt * 1.6f))

        val deltaLoud = (overall - baselineOverall).coerceAtLeast(0f)
        val targetChorus = ((deltaLoud * 5.2f) + ((overall - 0.32f).coerceAtLeast(0f) * 1.75f)).coerceIn(0f, 1f)
        val chorusRate = if (targetChorus > chorusIntensity) 3.4f else 1.15f
        chorusIntensity += (targetChorus - chorusIntensity) * (1f - kotlin.math.exp(-dt * chorusRate))

        val bassJump = ((bass - baselineBass - 0.020f).coerceAtLeast(0f) * 5.6f)
        if (bassJump > beatHit) {
            beatHit = bassJump.coerceIn(0f, 1f)
        } else {
            beatHit *= kotlin.math.exp(-dt * 6.5f)
            if (beatHit < 0.01f) beatHit = 0f
        }

        noteOnset *= kotlin.math.exp(-dt * 5.5f)
        if (noteOnset < 0.01f) noteOnset = 0f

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
            val hzPerBin = sampleRateHz / captureSize.toFloat().coerceAtLeast(128f)
            val scanBins = minOf(maxPairs, 128)
            if (magsBuf.size < scanBins) magsBuf = FloatArray(scanBins)
            val mags = magsBuf
            for (k in 1 until scanBins) {
                val mag = hypot(fftBuf[2 * k].toFloat(), fftBuf[2 * k + 1].toFloat())
                mags[k] = mag
                rawEnergy += mag
                if (mag > framePeak) framePeak = mag
            }

            if (rawEnergy > 1.8f || wavePeak > 0.012f) {
                lastNonZeroAudioMs = nowMs
            }

            // BeatWall v23.5 — Confidence-Gated Harmonic Product Spectrum (HPS) Pitch Tracking:
            // Multiplies fundamental * 2nd * 3rd harmonics so bass drums/overtones don't hijack Indian Classical swaras.
            val melLoBin = (110f / hzPerBin).toInt().coerceIn(2, (scanBins / 3).coerceAtLeast(3))
            val melHiBin = (1200f / hzPerBin).toInt().coerceIn(melLoBin + 2, (scanBins / 3).coerceAtLeast(melLoBin + 2))
            var bestMelBin = melLoBin
            var bestHps = 0f
            var hpsSum = 0f
            var hpsCount = 0
            for (k in melLoBin..melHiBin) {
                val m1 = mags[k]
                val m2 = if (2 * k < scanBins) mags[2 * k] else 1f
                val m3 = if (3 * k < scanBins) mags[3 * k] else 1f
                val score = m1 * (0.35f + m2) * (0.25f + m3)
                hpsSum += score
                hpsCount++
                if (score > bestHps) {
                    bestHps = score
                    bestMelBin = k
                }
            }
            val avgHps = if (hpsCount > 0) hpsSum / hpsCount else 0f
            val pitchConfident = mags[bestMelBin] > 3.2f && bestHps > avgHps * 2.8f

            // Dominant melodic pitch -> Swara (0..11) + octave (0..2) + normalized staff height (0..1)
            if (pitchConfident) {
                val freq = (bestMelBin * hzPerBin).coerceIn(110f, 1760f)
                val norm = ((ln(freq / 110f) / ln(16f))).coerceIn(0f, 1f)
                dominantPitchNorm += (norm - dominantPitchNorm) * 0.45f
                val semitonesFromC4 = (12.0 * ln(freq / 261.63) / ln(2.0)).toInt()
                val swara = ((semitonesFromC4 % 12) + 12) % 12
                dominantOctave = when {
                    freq < 240f -> 0
                    freq > 540f -> 2
                    else -> 1
                }
                if (swara != lastPitchSwara) {
                    dominantSwaraIndex = swara
                    lastPitchSwara = swara
                    noteOnset = maxOf(noteOnset, 0.85f)
                }
            }

            val peakTarget = framePeak.coerceIn(5f, 120f)
            rollingPeak = if (peakTarget > rollingPeak) {
                rollingPeak + (peakTarget - rollingPeak) * 0.25f
            } else {
                rollingPeak + (peakTarget - rollingPeak) * 0.025f
            }
            val refGain = rollingPeak.coerceAtLeast(6f)

            var bSum = 0f
            var bCnt = 0
            var mSum = 0f
            var mCnt = 0
            var tSum = 0f
            var tCnt = 0

            val bassHi = (220f / hzPerBin).toInt().coerceIn(3, 12)
            val midHi = (2000f / hzPerBin).toInt().coerceIn(bassHi + 4, 48)
            val trebHi = minOf(scanBins, 120)

            for (k in 1 until trebHi) {
                val mag = mags[k]
                val norm = (mag / refGain).coerceIn(0f, 1.25f)
                val punch = (norm * norm * 1.15f).coerceIn(0f, 1f)
                when {
                    k <= bassHi -> { bSum += punch; bCnt++ }
                    k <= midHi -> { mSum += punch; mCnt++ }
                    else -> { tSum += punch; tCnt++ }
                }
            }

            val bVal = maxOf(
                if (bCnt > 0) (bSum / bCnt).coerceIn(0f, 1f) else 0f,
                (wavePeak * 1.40f).coerceIn(0f, 0.88f)
            )
            val mVal = if (mCnt > 0) (mSum / mCnt).coerceIn(0f, 1f) else 0f
            val tVal = if (tCnt > 0) (tSum / tCnt).coerceIn(0f, 1f) else 0f

            val fastKick = ((bVal - prevSampleBass - 0.040f).coerceAtLeast(0f) * 5.2f).coerceIn(0f, 1f)
            if (fastKick > beatHit) beatHit = fastKick
            prevSampleBass = bVal

            val midJump = ((mVal - prevMidForOnset - 0.055f).coerceAtLeast(0f) * 4.5f).coerceIn(0f, 1f)
            if (midJump > noteOnset) noteOnset = midJump
            prevMidForOnset = mVal

            targetBass = bVal
            targetMid = mVal
            targetTreble = tVal
            targetOverall = (bVal * 0.44f + mVal * 0.38f + tVal * 0.18f).coerceIn(0f, 1f)

            for (i in 0 until 12) {
                val kStart = (1 + (i * i) / 2).coerceIn(1, scanBins - 2)
                val kEnd = (kStart + 1 + i / 2).coerceIn(kStart + 1, scanBins)
                var peak = 0f
                for (k in kStart until kEnd) {
                    val mag = mags[k]
                    val norm = (mag / refGain).coerceIn(0f, 1.25f)
                    val shaped = (norm * norm * 1.18f).coerceIn(0f, 1f)
                    if (shaped > peak) peak = shaped
                }
                targetBins24[11 - i] = peak
                targetBins24[12 + i] = peak
            }
        } catch (_: Throwable) {
            lastAttachFailMs = nowMs
            release()
        }
    }

    companion object {
        private const val ATTACH_RETRY_BACKOFF_MS = 5_000L
    }
}
