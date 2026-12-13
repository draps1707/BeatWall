package com.beatwall.lyrics

import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import com.beatwall.lyrics.spotify.MoodDialMatrix
import com.beatwall.lyrics.spotify.MoodPreset
import com.beatwall.lyrics.spotify.SpotifyPrefsStore
import android.service.wallpaper.WallpaperService
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Choreographer
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

object BeatWallHealthSnapshot {
    @Volatile var thermalTierLabel: String = "Cool · 60/120 Hz"
    @Volatile var activeLyricStyleLabel: String = "Auto"
}

class BeatWallService : WallpaperService() {

    private enum class LyricComposition {
        DIAGONAL_FLOW,
        SACRED_MANUSCRIPT,
        EDITORIAL_MARGIN,
        CASCADING_STANZA,
        MUSICAL_STAFF_POETRY,
        RAGA_SWARA_FLOW,
        MONOLITH_FOCUS,
        GOLDEN_ARCHWAY_POETRY,
        EPIC_VERSE,
        CALLIGRAPHIC_POETRY,
        DRIFTING_WORDS,
        KINETIC_SPOTLIGHT,
        DUET_DIALOGUE,
        GHOST_ECHO,
        SWISS_TIMECODE,
        NEON_HOLLOW,
        CINEMA_SUBTITLES,
        POSTER_STACK,
        WATERLINE_MIRROR,
        TYPEWRITER_NOTEBOOK,
        RIGHT_SPINE_MAGAZINE,
        COUPLET_PROGRESS,
        RIBBON_WAVE,
        SPLIT_CHROMA_FOIL,
        WORD_AIR_REVEAL,
        CENTER_OUT_BLOOM,
        SINGLE_WORD_PULSE,
        ARCHITECTURAL_STAIRCASE,
        WHISPER_ECHO_DOUBLE,
        BOOK_DROP_CAP,
        CINEMA_HORIZON_RAILS
    }

    override fun onCreate() {
        super.onCreate()
        MediaListenerService.requestRebindSafe(this)
    }

    override fun onCreateEngine(): Engine = BeatWallEngine()

    inner class BeatWallEngine : Engine(),
        Choreographer.FrameCallback,
        MediaSessionTracker.Listener {

        private val keyguardManager =
            getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        private val powerManager =
            getSystemService(Context.POWER_SERVICE) as PowerManager
        private val batteryManager =
            getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        private val tracker = MediaSessionTracker.getInstance(applicationContext)
        private val artProcessor = ArtEffectProcessor()
        private val landscapeEngine = LandscapeEngine()
        private val auraEngine = InfiniteGalleryEngine.getInstance(applicationContext)
        private val galleryEngineListener = object : InfiniteGalleryEngine.EngineListener {
            override fun onNeedRedraw() {
                postRender {
                    if (visible && surfaceReady) {
                        drawSingleStaticFrame()
                        if (powerManager.isInteractive) {
                            updateLoopState()
                        }
                    }
                }
            }
            override fun onColorsChanged() {
                mainHandler.removeCallbacks(deferredColorsRunnable)
                mainHandler.postDelayed(deferredColorsRunnable, 850L)
            }
        }
        private val sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        private var auraConfig: AuraConfig = AuraPreferences.load(applicationContext)
        private var lyricsOffsetMs: Long = GalleryPreferences.getLyricsOffsetMs(applicationContext).toLong()
        private var targetPageOffset = 0f
        private val deviceSense = DeviceSenseEngine(applicationContext)
        private var smartSenseEnabled: Boolean = GalleryPreferences.getSmartSenseEnabled(applicationContext)
        private var rawTiltX = 0f
        private var rawTiltY = 0f
        private var smoothTiltX = 0f
        private var smoothTiltY = 0f
        private var tiltRegistered = false
        private var prevChargingState: Boolean? = null
        private var smoothZoom = 0f
        private var pauseMeltAlpha = 1f

        private val senseRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val edgeHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val romanSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        private val ghostWatermarkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        }
        private val timecodeGutterPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.LEFT
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }
        private val dropCapPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.LEFT
        }
        private var cachedFoilTop: Int = 0
        private var cachedFoilBot: Int = 0
        private var cachedFoilHeight: Float = -1f
        private var cachedFoilShader: LinearGradient? = null
        private fun getCachedVerticalFoilShader(topCol: Int, botCol: Int, h: Float): LinearGradient {
            val qH = (h / 8f).toInt() * 8f
            val cur = cachedFoilShader
            if (cur != null && cachedFoilTop == topCol && cachedFoilBot == botCol && cachedFoilHeight == qH) {
                return cur
            }
            val safeH = qH.coerceAtLeast(16f)
            val grad = LinearGradient(0f, 0f, 0f, safeH, topCol, botCol, Shader.TileMode.CLAMP)
            cachedFoilTop = topCol
            cachedFoilBot = botCol
            cachedFoilHeight = qH
            cachedFoilShader = grad
            return grad
        }
        private val recentLyricStyles = ArrayDeque<LyricComposition>()
        private val nonLyricStageEngine = NonLyricStageEngine()
        private var lastStylePickedTrackKey: String? = null
        private var lyricVsyncParity: Boolean = false
        private var lastBeatHapticMs: Long = 0L
        @Volatile private var cachedRomanSrc: String = ""
        @Volatile private var cachedRomanOut: String = ""
        private var lastSoundscapeSyncMs: Long = 0L

        private val tiltListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                val vals = event?.values ?: return
                if (vals.size >= 2) {
                    rawTiltX = (vals[0] / 9.81f).coerceIn(-1f, 1f)
                    rawTiltY = ((vals[1] - 4.5f) / 9.81f).coerceIn(-1f, 1f)
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        private fun updateTiltSensor() {
            val senseActive = smartSenseEnabled && visible && powerManager.isInteractive && !isLowBattery && !deviceSense.isHot && !cachedThermalThrottled
            deviceSense.setSensorsActive(senseActive)
            val sm = sensorManager ?: return
            // Ultra-cool 3D Floating-Glass Tilt: SENSOR_DELAY_NORMAL only while visible, awake, not low-battery, not Zen DND
            val shouldListen = senseActive && !deviceSense.isZenDnd && !deviceSense.isWarm
            if (shouldListen && !tiltRegistered) {
                val sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
                    ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                if (sensor != null) {
                    try {
                        sm.registerListener(tiltListener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                        tiltRegistered = true
                    } catch (_: Exception) {}
                }
            } else if (!shouldListen && tiltRegistered) {
                try { sm.unregisterListener(tiltListener) } catch (_: Exception) {}
                tiltRegistered = false
                rawTiltX = 0f
                rawTiltY = 0f
            }
        }
        // Pillar 2 (One UI 9 Butter): Dedicated display-priority render thread so Main UI Thread
        // NEVER blocks One UI binder callbacks (onZoomChanged, onVisibilityChanged, onOffsetsChanged).
        private val mainHandler = Handler(Looper.getMainLooper())
        private val renderThread = HandlerThread("BeatWallRender", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        private val renderHandler = Handler(renderThread.looper)
        private val choreographer: Choreographer = run {
            var ch: Choreographer? = null
            val latch = CountDownLatch(1)
            renderHandler.post {
                ch = Choreographer.getInstance()
                latch.countDown()
            }
            try { latch.await(500L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
            ch ?: Choreographer.getInstance()
        }

        private fun postRender(block: () -> Unit) {
            if (Looper.myLooper() == renderThread.looper) {
                block()
            } else {
                renderHandler.post(block)
            }
        }

        private fun runOnRenderSync(block: () -> Unit) {
            if (Looper.myLooper() == renderThread.looper) {
                block()
                return
            }
            val latch = CountDownLatch(1)
            val posted = renderHandler.post {
                try { block() } finally { latch.countDown() }
            }
            if (posted) {
                try { latch.await(250L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
            }
        }
        private val proceduralAnimator = ProceduralAnimator()
        private val beatReactor = AudioBeatReactor(applicationContext)
        private var currentClassicalMood = ClassicalMood(InstrumentalStyle.GENERAL)
        // BeatWall v24.3.1 — 2-slot LRU dark-OLED backdrop cache (zero disk/decode thrashing during crossfades)
        private var backdropCacheKey0: String? = null
        private var backdropCacheBmp0: Bitmap? = null
        private var backdropCacheKey1: String? = null
        private var backdropCacheBmp1: Bitmap? = null
        private val backdropDstRect = RectF()
        private val backdropBmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // 6-slot quantized vertical LinearGradient cache for drawUpperAuroraCurtains (0 per-frame GPU shader allocs)
        private val auroraShaderKeys = IntArray(6) { Int.MIN_VALUE }
        private val auroraShaders = arrayOfNulls<LinearGradient>(6)
        private var auroraShaderCursor = 0
        private val auroraMatrix = Matrix()
        // BeatWall v27.1 — Zero-allocation pre-allocated render lookup tables
        private val serenePathBuf = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 4, 2)
        private val sereneStaffBuf = floatArrayOf(0.24f, 0.36f, 0.48f, 0.62f, 0.74f, 0.58f, 0.42f, 0.30f)
        private val sereneKindsBuf = intArrayOf(0, 1, 2, 0, 4, 1, 3, 5)
        private val driftWaveYBuf = floatArrayOf(-0.14f, 0.14f, -0.11f, 0.12f, -0.13f, 0.11f, -0.10f, 0.13f, 0f)
        private val driftWaveAngBuf = floatArrayOf(-3.2f, 2.8f, -2.5f, 3.0f, -2.6f, 2.4f, -2.8f, 2.2f, 0f)

        private val density = resources.displayMetrics.density

        private var visible = false
        private var surfaceReady = false
        private var width = 1080
        private var height = 2400
        private var lastHiddenAtMs = 0L

        private var isCharging = false
        private var isLowBattery = false
        private var lastEnvCacheMs = 0L

        // Tracks One UI launcher zoom (0f = Home screen, >0.12f = app open/close or drawer blur)
        // so BeatWall yields GPU budget to One UI's compositor during app transitions.
        private var wallpaperZoom = 0f

        // 24-slot quantized RadialGradient ring cache (eliminates ~1,200 allocations/sec at 120 Hz)
        private val softRadialColors = IntArray(24) { Int.MIN_VALUE }
        private val softRadialShaders = arrayOfNulls<RadialGradient>(24)
        private var softRadialCursor = 0

        private fun getCachedSoftRadialShader(colWithAlpha: Int): RadialGradient {
            val rgb = colWithAlpha and 0x00FFFFFF
            val qA = (((Color.alpha(colWithAlpha) + 4) / 8) * 8).coerceIn(0, 255)
            val key = rgb or (qA shl 24)
            for (i in softRadialColors.indices) {
                val sh = softRadialShaders[i]
                if (sh != null && softRadialColors[i] == key) return sh
            }
            val midCol = rgb or (((qA * 0.35f).toInt()) shl 24)
            val built = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(key, midCol, Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            val idx = softRadialCursor
            softRadialCursor = (softRadialCursor + 1) % softRadialShaders.size
            softRadialColors[idx] = key
            softRadialShaders[idx] = built
            return built
        }

        // 16-slot quantized LinearGradient cache for zero-allocation 120 Hz karaoke sweeps
        private val sweepShaderKeys = LongArray(16) { Long.MIN_VALUE }
        private val sweepShaders = arrayOfNulls<LinearGradient>(16)
        private var sweepShaderCursor = 0
        private val interludeNotes = arrayOf("♪", "♫", "♩", "♬", "♪", "♫", "♩", "♬")
        private val lyricHslBuf = FloatArray(3)
        private val nbHslBuf = FloatArray(3)


        private fun getCachedSweepShader(sungCol: Int, unsungCol: Int): LinearGradient {
            val sA = (((Color.alpha(sungCol) + 4) / 8) * 8).coerceIn(0, 255)
            val uA = (((Color.alpha(unsungCol) + 4) / 8) * 8).coerceIn(0, 255)
            val sQ = (sungCol and 0x00FFFFFF) or (sA shl 24)
            val uQ = (unsungCol and 0x00FFFFFF) or (uA shl 24)
            val key = (sQ.toLong() shl 32) or (uQ.toLong() and 0xFFFFFFFFL)
            for (i in sweepShaderKeys.indices) {
                val sh = sweepShaders[i]
                if (sh != null && sweepShaderKeys[i] == key) return sh
            }
            val built = LinearGradient(
                -1f, 0f, 1f, 0f,
                intArrayOf(sQ, uQ),
                null, Shader.TileMode.CLAMP
            )
            val idx = sweepShaderCursor
            sweepShaderCursor = (sweepShaderCursor + 1) % sweepShaders.size
            sweepShaderKeys[idx] = key
            sweepShaders[idx] = built
            return built
        }

        private fun boostLyricAccent(accentColor: Int): Int {
            ColorUtils.colorToHSL(accentColor, lyricHslBuf)
            // High-vibrancy jewel saturation & crisp luminance so album colors sparkle over rich backdrops
            lyricHslBuf[1] = lyricHslBuf[1].coerceIn(0.86f, 1.0f)
            lyricHslBuf[2] = lyricHslBuf[2].coerceIn(0.68f, 0.82f)
            return ColorUtils.HSLToColor(lyricHslBuf)
        }

        // Instant live refresh when Quick Settings tile or MainActivity changes Aura or Biomes settings
        private val prefsChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            postRender {
                if (GalleryPreferences.isGalleryWeatherKey(key)) {
                    auraEngine.reloadGalleryConfig()
                    if (visible && surfaceReady && powerManager.isInteractive) {
                        updateLoopState()
                    }
                }
                if (GalleryPreferences.isLyricsKey(key)) {
                    lyricsOffsetMs = GalleryPreferences.getLyricsOffsetMs(applicationContext).toLong()
                    smartSenseEnabled = GalleryPreferences.getSmartSenseEnabled(applicationContext)
                    updateTiltSensor()
                    if (visible && surfaceReady && powerManager.isInteractive) {
                        snapToCurrentPosition(forceHardSnap = false)
                        updateLoopState()
                    }
                }
                if (AuraPreferences.isAuraKey(key)) {
                    val prevMode = auraConfig.mode
                    auraConfig = AuraPreferences.load(applicationContext)
                    updateTiltSensor()
                    if (key == AuraPreferences.KEY_AURA_SHUFFLE_SEED && auraConfig.mode == WallpaperMode.AURA) {
                        auraEngine.advanceImmediately()
                    }
                    if (key == AuraPreferences.KEY_AURA_LYRIC_STYLE || key == AuraPreferences.KEY_AURA_PHONETIC_ROMAN) {
                        lastStylePickedTrackKey = null
                        rebuildLayoutsIfNeeded(force = true)
                        snapToCurrentPosition(forceHardSnap = true)
                    }
                    if (key == AuraPreferences.KEY_AURA_NON_LYRIC_STAGE) {
                        nonLyricStageEngine.resetSelectionCache()
                    }
                    if (prevMode != auraConfig.mode || key == AuraPreferences.KEY_AURA_PINNED_PALETTE || key == AuraPreferences.KEY_AURA_SHUFFLE_SEED) {
                        mainHandler.removeCallbacks(deferredColorsRunnable)
                        mainHandler.postDelayed(deferredColorsRunnable, 900L)
                    }
                    if (visible && surfaceReady && powerManager.isInteractive) {
                        updateLoopState()
                    }
                }
                if (key == null || key == "loc_lat" || key == "loc_lon" || key == "loc_city" ||
                    key == "sky_preview_minute" || key == "preview_day_of_year" || key == "weather_ts"
                ) {
                    lastEnvCacheMs = 0L
                    lastSkyComputeMs = 0L
                    if (visible && surfaceReady && powerManager.isInteractive) {
                        scheduleNextFrame()
                    }
                }
            }
        }

        // Debounced SystemUI color notification (fires after crossfade finishes so One UI never hitches mid-transition)
        private val deferredColorsRunnable = Runnable {
            try {
                notifyColorsChanged()
            } catch (_: Exception) {
            }
        }

        // Long-idle-only session resync (runs after unlock animation finishes, never blocking Frame 1)
        private val deferredSessionRefreshRunnable = Runnable {
            if (visible && powerManager.isInteractive) tracker.refreshActiveSessions()
        }

        // Pillar 4 (One UI 9 Butter): Defer sky/astronomy invalidation by 450ms so Frame 1 of unlock/app-close is instant
        private val deferredEnvRefreshRunnable = Runnable {
            if (visible && powerManager.isInteractive) {
                lastSkyComputeMs = 0L
                lastEnvCacheMs = 0L
                if (needsAnimation()) scheduleNextFrame()
            }
        }
        private var cachedDay = 1
        private var cachedDayOfYear = 1
        private var cachedMin = 720
        private var cachedLoc = SavedLocation(22.2604, 84.8536, "Rourkela")
        private var cachedWeather = WeatherState(SkyWeather.CLEAR, 8f, 10, 50)

        private var activeState: ActiveTrackState? = null
        private var prevState: ActiveTrackState? = null
        private var isCrossfading = false
        private var crossfadeProgress = 1f
        private var crossfadeStartNanos = 0L
        private val crossfadeDurationNanos = 1_350_000_000L

        private var lyricsAlpha = 0f
        private var lyricsAlphaVel = 0f
        private var targetLyricsAlpha = 0f
        private var eqAmp = 0f
        private var eqVel = 0f
        private var lyricPaceScale = 1.0f
        private var gapRelaxFactor = 0.0f
        private var targetEqAmp = 0f
        private var lockBlend = if (keyguardManager.isKeyguardLocked) 1f else 0f
        private var lockVel = 0f
        private var studioPhase = 0.0
        private var studioOmega = 0.0
        private var calmSwell = 0.25f
        private var calmBass = 0.22f
        private var calmTreble = 0.20f
        private var motePhase = 0.0
        private var vocalStageBlend = 0f
        private val waterRippleAge = FloatArray(2) { -1f }
        private var waterRippleCooldown = 1.6f
        private val auroraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val motePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val auroraPath = Path()
        private val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var vignetteW = 0
        private var vignetteH = 0

        private var currentLyricComposition = LyricComposition.DIAGONAL_FLOW
        private var centeredLayouts: List<StaticLayout> = emptyList()
        private var lyricYCenters: FloatArray = FloatArray(0)
        private var lyricMaxLineW: FloatArray = FloatArray(0)
        private var lyricIsRefrain: BooleanArray = BooleanArray(0)
        private var lyricWords: Array<Array<String>> = emptyArray()
        private var avgLineStep = 140f
        private var refrainBloomSmooth = 0f

        private var prevLyricComposition = LyricComposition.DIAGONAL_FLOW
        private var prevCenteredLayouts: List<StaticLayout> = emptyList()
        private var prevLyricYCenters: FloatArray = FloatArray(0)
        private var prevLyricMaxLineW: FloatArray = FloatArray(0)
        private var prevLyricIsRefrain: BooleanArray = BooleanArray(0)
        private var prevLyricWords: Array<Array<String>> = emptyArray()
        private val velvetHsvBuf = FloatArray(3)
        private var cachedThermalWarm = false
        private var cachedThermalThrottled = false
        private val trimIdleBackdropsRunnable = Runnable {
            if (!visible) {
                try { backdropCacheBmp0?.recycle() } catch (_: Throwable) {}
                try { backdropCacheBmp1?.recycle() } catch (_: Throwable) {}
                backdropCacheBmp0 = null
                backdropCacheKey0 = null
                backdropCacheBmp1 = null
                backdropCacheKey1 = null
            }
        }
        private var prevAvgLineStep = 140f
        private var prevSpringY = 0f
        private var prevLyricsAlpha = 0f
        private var measuredTrackKey: String? = null
        private var measuredLyricsRef: List<LyricLine>? = null

        private var headerTitleLayout: StaticLayout? = null
        private var headerTitleCacheKey: String? = null

        private var currentLineIndex = -1
        private var springY = 0f
        private var springVelocity = 0f
        private var targetY = 0f
        private var lastFrameNanos = 0L
        private var lastDrawNanos = 0L
        private var musicVsyncCounter = 0
        private var currentRequestedHz = -1f
        private var cachedPreferredHighFrameRate: Float? = null
        private var frameScheduled = false
        private var lowRateCallbackPending = false
        // When the scene is in its low-motion mode, avoid waking the render loop
        // on every display vsync. A delayed main-thread callback re-enters the
        // Choreographer at roughly 30 fps; high-motion/music scenes remain vsync-driven.
        private var cachedHourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        private var lastHourCheckMs = 0L
        private var cachedKeyguardLocked = keyguardManager.isKeyguardLocked
        private var cachedInteractive = powerManager.isInteractive
        private var lastSysStateCheckMs = 0L
        private var lastReactorWanted = false
        private var pauseMeltWakeScheduled = false
        private val pauseMeltWakeRunnable = Runnable {
            pauseMeltWakeScheduled = false
            if (visible && surfaceReady) updateLoopState()
        }

        private fun refreshSystemStatesIfNeeded(force: Boolean = false) {
            val nowMs = android.os.SystemClock.elapsedRealtime()
            if (force || nowMs - lastSysStateCheckMs >= 250L) {
                lastSysStateCheckMs = nowMs
                cachedKeyguardLocked = keyguardManager.isKeyguardLocked
                cachedInteractive = powerManager.isInteractive
                val thermalStatus = try {
                    powerManager.currentThermalStatus
                } catch (_: Throwable) { PowerManager.THERMAL_STATUS_NONE }
                cachedThermalWarm = thermalStatus >= PowerManager.THERMAL_STATUS_LIGHT
                cachedThermalThrottled = thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
                BeatWallHealthSnapshot.thermalTierLabel = when {
                    deviceSense.isHot -> "Hot · 30 Hz"
                    cachedThermalThrottled -> "Moderate · 40 Hz"
                    cachedThermalWarm || deviceSense.isWarm -> "Warm · 60 Hz"
                    else -> "Cool · 60/120 Hz"
                }
            }
            if (force || nowMs - lastHourCheckMs >= 30_000L) {
                lastHourCheckMs = nowMs
                cachedHourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            }
        }

        // Zero-allocation live pitch notation ring buffer (Swaralipi + Western 5-Line Staff)
        private val notationSlotCount = 14
        private val noteSlotX = FloatArray(14) { -1f }
        private val noteSlotPitch = FloatArray(14) { 0.5f }
        private val noteSlotSwara = IntArray(14)
        private val noteSlotOctave = IntArray(14) { 1 }
        private val noteSlotKind = IntArray(14)
        private var noteSpawnTimer = 0f
        private var noteNextSlot = 0
        private var stringPluckAmp = 0f
        private var tablaRippleRadius = 0f
        private var tablaRippleAlpha = 0f
        // Stationary 8-Swara Illuminated Scale (Sa Re Ga Ma Pa Dha Ni Sa') — calm, instantly legible
        private val scaleDevanagari = arrayOf("सा", "रे", "ग", "म", "प", "ध", "नि", "सां")
        private val scaleRoman = arrayOf("Sa", "Re", "Ga", "Ma", "Pa", "Dha", "Ni", "Sa'")
        private val chromaticToScale = intArrayOf(0, 1, 1, 2, 2, 3, 3, 4, 5, 5, 6, 6)
        private val swaraGlow = FloatArray(8)
        private var activeScaleIdx = 0
        private var pendingScaleIdx = 0
        private var pendingScaleHoldSec = 0f
        private var calmFallbackTimer = 0f
        private var calmFallbackStep = 0
        private val rayPos = FloatArray(2)
        private val rayTan = FloatArray(2)
        private val swaraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        private val heroTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        private val heroArtistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        private val clefPath = Path()

        // BeatWall v24.5 — Zero-allocation Luminous Golden Musical Notes & Stardust rising from instruments/wave
        private val risingNoteCount = 10
        private val riseAge = FloatArray(10) { -1f }
        private val riseDur = FloatArray(10) { 6.8f }
        private val riseStartX = FloatArray(10) { 0.5f }
        private val riseDriftX = FloatArray(10) { 0.08f }
        private val riseSwayPhase = FloatArray(10)
        private val riseSwayAmp = FloatArray(10) { 0.035f }
        private val riseScale = FloatArray(10) { 1f }
        private val riseTilt = FloatArray(10)
        private val riseGlyph = IntArray(10)
        private var riseSpawnTimer = 0.25f
        private var riseRngState = 0x5A17C391
        private val risingNoteGlyphs = arrayOf("♪", "♫", "♩", "♪", "♫", "♬", "♪", "𝄞")
        private val risingNotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        }
        // BeatWall v25.0 — Bundled Museum-Grade Editorial, Script & Devanagari Calligraphy Fonts
        private val fontEditorialBoldItalic: Typeface = loadAssetFont("fonts/cormorant_bold_italic.ttf", Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC))
        private val fontEditorialItalic: Typeface = loadAssetFont("fonts/cormorant_italic.ttf", Typeface.create(Typeface.SERIF, Typeface.ITALIC))
        private val fontCalligraphyScript: Typeface = loadAssetFont("fonts/dancing_script_bold.ttf", Typeface.create(Typeface.SERIF, Typeface.ITALIC))
        private val fontBrushBold: Typeface = loadAssetFont("fonts/pacifico_regular.ttf", Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC))
        private val fontQuillScript: Typeface = loadAssetFont("fonts/pinyon_script_regular.ttf", Typeface.create(Typeface.SERIF, Typeface.ITALIC))
        private val fontHandwrittenBold: Typeface = loadAssetFont("fonts/caveat_bold.ttf", Typeface.create(Typeface.SERIF, Typeface.BOLD))
        private val fontDisplaySwash: Typeface = loadAssetFont("fonts/playfair_bold_italic.ttf", Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC))
        private val fontClassicalSerif: Typeface = loadAssetFont("fonts/cinzel_bold.ttf", Typeface.create(Typeface.SERIF, Typeface.BOLD))
        private val fontDevanagariSerif: Typeface = loadAssetFont("fonts/devanagari_serif_bold.ttf", Typeface.create(Typeface.SERIF, Typeface.BOLD))
        private val fontModernSansBold: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        private val fontModernSansHeavy: Typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        private val fontModernSansLight: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        private val fontCondensedBold: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        private val fontMonospaceBold: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        private val fontBookSerif: Typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        private val fontUltraThin: Typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        private val fontCondensedLight: Typeface = Typeface.create("sans-serif-condensed-light", Typeface.NORMAL)
        private val fontIndicSans: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        private val fontIndicLight: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        private val screenXfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)

        private fun loadAssetFont(assetPath: String, fallback: Typeface): Typeface {
            return try {
                Typeface.createFromAsset(applicationContext.assets, assetPath)
            } catch (_: Throwable) {
                fallback
            }
        }

        private val risingDustPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val lowRateFrameRunnable = Runnable {
            lowRateCallbackPending = false
            refreshSystemStatesIfNeeded(true)
            if (frameScheduled && visible && surfaceReady && cachedInteractive) {
                choreographer.postFrameCallback(this)
            } else {
                frameScheduled = false
            }
        }
        private var cachedSkySnapshot: SkySnapshot? = null
        private var lastSkyComputeMs = 0L
        private var lastSkyPreviewMin = Int.MIN_VALUE

        private fun effectiveTimeMillisAndMinute(): Pair<Long, Int> {
            val prevMin = LocationStore.getPreviewMinute(applicationContext)
            if (prevMin >= 0) {
                val cal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, prevMin / 60)
                    set(Calendar.MINUTE, prevMin % 60)
                }
                return cal.timeInMillis to prevMin
            }
            return System.currentTimeMillis() to currentMinuteOfDay()
        }

        private fun getSkySnapshot(isLock: Boolean): SkySnapshot {
            val prevMin = LocationStore.getPreviewMinute(applicationContext)
            val nowMs = System.currentTimeMillis()
            val existing = cachedSkySnapshot
            if (existing != null && prevMin == lastSkyPreviewMin && lastSkyComputeMs > 0L &&
                (prevMin >= 0 || kotlin.math.abs(nowMs - lastSkyComputeMs) < 30_000L)
            ) {
                return existing
            }
            val loc = LocationStore.load(applicationContext)
            val (targetMs, _) = effectiveTimeMillisAndMinute()
            val snap = SkyAstronomy.compute(targetMs, loc.lat, loc.lon)
            val horizonY = height * 0.66f
            val topY = height * 0.08f
            visibleStarCount = SkyAstronomy.projectStars(
                snap.lstDeg, snap.latDeg, width, horizonY, topY,
                starX, starY, starR, starCol, starMag
            )
            visibleMwCount = SkyAstronomy.projectMilkyWay(
                snap.lstDeg, snap.latDeg, width, horizonY, topY, mwX, mwY
            )
            cachedSkySnapshot = snap
            lastSkyComputeMs = nowMs
            lastSkyPreviewMin = prevMin
            return snap
        }

        // Pre-allocated sidereal star & Milky Way projection buffers (updated once every 30s, 0 allocations/frame)
        private val maxStars = 120
        private var visibleStarCount = 0
        private val starX = FloatArray(maxStars)
        private val starY = FloatArray(maxStars)
        private val starR = FloatArray(maxStars)
        private val starCol = IntArray(maxStars)
        private val starMag = FloatArray(maxStars)
        private val mwX = FloatArray(10)
        private val mwY = FloatArray(10)
        private var visibleMwCount = 0

        // Reusable shader matrix (zero per-frame allocations at 120 Hz)
        private val shaderMatrix = Matrix()

        private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
            isDither = true
        }
        private val backlightPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            isDither = true
        }
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.TRANSPARENT
        }
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x38FFFFFF
            strokeWidth = 2.0f
        }
        private val coverProgressGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 4.0f * density
        }
        private val coverProgressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 2.0f * density
        }
        private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            isDither = true
        }
        private val baselinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val eqBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val spotlightPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            isDither = true
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val instNotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        private val ribbonPath = Path()
        private val instNotes = arrayOf("♪", "♫", "♬")

        private val headerTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textAlign = Paint.Align.LEFT
            letterSpacing = -0.02f
        }
        private val headerArtistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = 0xC4FFFFFF.toInt()
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            textAlign = Paint.Align.LEFT
            letterSpacing = 0.015f
        }
        private fun createLyricTextPaint(): TextPaint = TextPaint(
            Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG
        ).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            isDither = true
        }
        private var activeLyricPaint = createLyricTextPaint()
        private var prevLyricPaint = createLyricTextPaint()
        private val lyricMeasurePaint = createLyricTextPaint()
        private val studioTimerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = 0xCCFFFFFF.toInt()
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.08f
        }

        private val clipPath = Path()
        private val coverRimPath = Path()
        private val coverProgressPath = Path()
        private val pathMeasure = PathMeasure()
        private val moonPath = Path()
        private val moonCutPath = Path()
        private val miniArtRect = RectF()
        private val eqBarRect = RectF()
        private val arcRect = RectF()
        private val backdropRect = RectF()
        private val lockLyricsClip = RectF()
        private val homeLyricsClip = RectF()

        private val systemReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                postRender {
                    when (intent?.action) {
                        Intent.ACTION_SCREEN_OFF -> {
                            if (auraConfig.mode == WallpaperMode.AURA && activeState?.isPlaying != true) {
                                auraEngine.advanceOnScreenOff()
                            }
                            stopLoop()
                            return@postRender
                        }
                        Intent.ACTION_SCREEN_ON -> {
                            if (auraConfig.mode == WallpaperMode.AURA) {
                                auraEngine.ensureNextPrefetched()
                            }
                            if (visible && surfaceReady) {
                                drawSingleStaticFrame()
                            }
                        }
                        Intent.ACTION_USER_PRESENT -> {
                            if (smartSenseEnabled && !isLowBattery && !deviceSense.isZenDnd) {
                                deviceSense.triggerUnlockRipple()
                            }
                            if (visible && surfaceReady) {
                                drawSingleStaticFrame()
                            }
                        }
                        Intent.ACTION_BATTERY_CHANGED -> updateBatteryFlags(intent)
                        PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> updateBatteryFlags(null)
                        NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                            deviceSense.refreshDndState()
                            updateTiltSensor()
                        }
                    }
                    if (visible && powerManager.isInteractive) {
                        snapToCurrentPosition()
                        updateLoopState()
                    } else {
                        stopLoop()
                    }
                }
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder?) {
            super.onCreate(surfaceHolder)
            setTouchEventsEnabled(false)
            tracker.addListener(this)
            auraEngine.addEngineListener(galleryEngineListener)
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            }
            val stickyBatt = ContextCompat.registerReceiver(
                this@BeatWallService,
                systemReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            updateBatteryFlags(stickyBatt)
            VaultSyncWorker.schedulePeriodicSync(applicationContext)
            com.beatwall.lyrics.spotify.MoodDialWidgetProvider.refreshAllWidgets(applicationContext)
            applicationContext.getSharedPreferences("beatwall_prefs", Context.MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(prefsChangeListener)
        }

        override fun onDestroy() {
            runOnRenderSync {
                beatReactor.release()
                try { backdropCacheBmp0?.recycle() } catch (_: Throwable) {}
                try { backdropCacheBmp1?.recycle() } catch (_: Throwable) {}
                backdropCacheBmp0 = null
                backdropCacheKey0 = null
                backdropCacheBmp1 = null
                backdropCacheKey1 = null
                deviceSense.release()
                stopLoop()
                renderHandler.removeCallbacks(deferredEnvRefreshRunnable)
                renderHandler.removeCallbacks(deferredSessionRefreshRunnable)
                if (tiltRegistered) {
                    try { sensorManager?.unregisterListener(tiltListener) } catch (_: Exception) {}
                    tiltRegistered = false
                }
            }
            mainHandler.removeCallbacks(deferredColorsRunnable)
            try { renderThread.quitSafely() } catch (_: Exception) {}
            try {
                applicationContext.getSharedPreferences("beatwall_prefs", Context.MODE_PRIVATE)
                    .unregisterOnSharedPreferenceChangeListener(prefsChangeListener)
            } catch (_: Exception) {
            }
            tracker.removeListener(this)
            auraEngine.removeEngineListener(galleryEngineListener)
            artProcessor.releaseCircadian()
            try {
                unregisterReceiver(systemReceiver)
            } catch (_: Exception) {
            }
            super.onDestroy()
        }

        private fun updateBatteryFlags(battIntent: Intent?) {
            if (battIntent != null) {
                val status = battIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                val level = battIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = battIntent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                val pct = ((level * 100) / scale).coerceIn(0, 100)
                isLowBattery = (!isCharging && pct in 0..14) || powerManager.isPowerSaveMode
            } else {
                val pct = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
                isCharging = batteryManager.isCharging
                isLowBattery = (!isCharging && pct in 0..14) || powerManager.isPowerSaveMode
            }
            val wasCharging = prevChargingState
            prevChargingState = isCharging
            if (wasCharging == false && isCharging && visible && powerManager.isInteractive) {
                // Charging shimmer removed per user feedback (keep edges 100% clean)
                if (activeState == null && auraConfig.mode == WallpaperMode.AURA && auraConfig.chargingRipple) {
                    auraEngine.triggerChargingRipple()
                }
            }
            updateTiltSensor()
            targetEqAmp = if (activeState?.isPlaying == true && !isLowBattery) 1f else 0f
        }

        private fun currentDayOfMonth(): Int = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)

        private fun currentMinuteOfDay(): Int {
            val cal = Calendar.getInstance()
            return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        }

        override fun onComputeColors(): WallpaperColors? {
            val art = activeState?.processedArt
            if (art != null) {
                return WallpaperColors(
                    Color.valueOf(art.lyricAccentColor),
                    Color.valueOf(art.primaryGlowColor),
                    Color.valueOf(art.secondaryGlowColor),
                    WallpaperColors.HINT_SUPPORTS_DARK_THEME
                )
            }
            if (auraConfig.mode == WallpaperMode.AURA) {
                return auraEngine.currentWallpaperColors()
            }
            val sky = getSkySnapshot(keyguardManager.isKeyguardLocked)
            val (_, effMin) = effectiveTimeMillisAndMinute()
            val circ = artProcessor.getCircadianTheme(currentDayOfMonth(), effMin, sky.sunAltDeg)
            return WallpaperColors(
                Color.valueOf(circ.accent),
                Color.valueOf(circ.primary),
                Color.valueOf(circ.secondary),
                WallpaperColors.HINT_SUPPORTS_DARK_THEME
            )
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            postRender {
                surfaceReady = true
                setSurfaceFrameRate(0f)
                updateLoopState()
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, format, w, h)
            postRender {
                width = w.coerceAtLeast(1)
                height = h.coerceAtLeast(1)
                cachedPreferredHighFrameRate = null
                lockLyricsClip.set(0f, height * 0.415f, width.toFloat(), height * 0.73f)
                homeLyricsClip.set(0f, height * 0.21f, width.toFloat(), height * 0.77f)
                headerTitleCacheKey = null
                lastSkyComputeMs = 0L
                rebuildLayoutsIfNeeded(force = true)
                if (visible) scheduleNextFrame()
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            runOnRenderSync {
                surfaceReady = false
                stopLoop()
            }
            super.onSurfaceDestroyed(holder)
        }

        override fun onOffsetsChanged(
            xOffset: Float,
            yOffset: Float,
            xOffsetStep: Float,
            yOffsetStep: Float,
            xPixelOffset: Int,
            yPixelOffset: Int
        ) {
            val mapped = ((xOffset - 0.5f) * 2f).coerceIn(-1f, 1f)
            postRender {
                targetPageOffset = mapped
                // Pillar 5: Always wake immediately on page swipe (cancels pending 41-50ms idle timer!)
                if (visible && surfaceReady && powerManager.isInteractive) {
                    updateLoopState()
                }
            }
        }

        override fun onZoomChanged(zoom: Float) {
            val z = zoom.coerceIn(0f, 1f)
            postRender {
                wallpaperZoom = z
                if (visible && powerManager.isInteractive) {
                    updateLoopState()
                }
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            postRender {
                this.visible = visible
                if (visible) {
                    renderHandler.removeCallbacks(trimIdleBackdropsRunnable)
                    val hiddenMs = if (lastHiddenAtMs > 0L) SystemClock.elapsedRealtime() - lastHiddenAtMs else 0L
                    if (activeState == null && auraConfig.mode == WallpaperMode.AURA) {
                        auraEngine.ensurePhotosLoaded()
                    }
                    // Immediately paint the fresh photo onto the surface (fixes S23 Ultra ultrasonic fingerprint-from-off stale buffer)
                    drawSingleStaticFrame()

                    if (powerManager.isInteractive) {
                        // Pillar 4: Defer sky/astronomy & session refreshes 450ms (strictly AFTER One UI's unlock/app-close animation!)
                        if (hiddenMs > 15_000L || lastEnvCacheMs == 0L) {
                            renderHandler.removeCallbacks(deferredEnvRefreshRunnable)
                            renderHandler.postDelayed(deferredEnvRefreshRunnable, 450L)
                        }
                        if (hiddenMs > 60_000L) {
                            renderHandler.removeCallbacks(deferredSessionRefreshRunnable)
                            renderHandler.postDelayed(deferredSessionRefreshRunnable, 450L)
                        } else {
                            tracker.resyncNow()
                        }
                        updateTiltSensor()
                        snapToCurrentPosition()
                        updateLoopState()
                    } else {
                        // One UI ultrasonic wake can fire onVisibilityChanged(true) ~10ms before isInteractive flips true
                        renderHandler.postDelayed({
                            if (this.visible && surfaceReady) {
                                drawSingleStaticFrame()
                                if (powerManager.isInteractive) {
                                    updateTiltSensor()
                                    snapToCurrentPosition()
                                    updateLoopState()
                                }
                            }
                        }, 65L)
                    }
                } else {
                    lastHiddenAtMs = SystemClock.elapsedRealtime()
                    renderHandler.removeCallbacks(deferredEnvRefreshRunnable)
                    renderHandler.removeCallbacks(deferredSessionRefreshRunnable)
                    renderHandler.removeCallbacks(trimIdleBackdropsRunnable)
                    renderHandler.postDelayed(trimIdleBackdropsRunnable, 12_000L)
                    updateTiltSensor()
                    stopLoop()
                }
            }
        }

        override fun onTrackStateChanged(state: ActiveTrackState?) {
            postRender {
            try {
                val prevKey = activeState?.trackKey
                val newKey = state?.trackKey
                val prevHadLyrics = activeState?.lyrics?.isNotEmpty() == true
                val artChanged = activeState?.processedArt !== state?.processedArt

                if (prevKey != newKey) {
                    if (state?.isPlaying == true) pauseMeltAlpha = 1f
                    if (activeState != null || state != null) {
                        // Preserve original outgoing scene if a rapid second metadata update arrives before dissolve begins
                        if (!isCrossfading || crossfadeProgress > 0.05f) {
                            val tmpPaint = prevLyricPaint
                            prevLyricPaint = activeLyricPaint
                            activeLyricPaint = tmpPaint
                            prevState = activeState
                            prevLyricComposition = currentLyricComposition
                            prevCenteredLayouts = centeredLayouts
                            prevLyricYCenters = lyricYCenters
                            prevLyricMaxLineW = lyricMaxLineW
                            prevLyricIsRefrain = lyricIsRefrain
                            prevLyricWords = lyricWords
                            prevAvgLineStep = avgLineStep
                            prevSpringY = springY
                            prevLyricsAlpha = lyricsAlpha
                        }
                        isCrossfading = true
                        crossfadeProgress = 0f
                        crossfadeStartNanos = 0L
                    }
                    currentLineIndex = -1
                    springY = 0f
                    springVelocity = 0f
                    targetY = 0f
                    if (state?.showLyrics != true || state.lyrics.isEmpty()) {
                        lyricsAlpha = 0f
                        lyricsAlphaVel = 0f
                    }
                    proceduralAnimator.setTrackSeed(state?.trackKey)
                    currentClassicalMood = if (state != null && !state.isNotebookLm) {
                        ClassicalMoodDetector.detect(state.title, state.artist)
                    } else {
                        ClassicalMood(InstrumentalStyle.GENERAL)
                    }
                } else if (artChanged && activeState != null && (!isCrossfading || crossfadeProgress > 0.15f)) {
                    prevState = activeState
                    prevCenteredLayouts = centeredLayouts
                    prevLyricYCenters = lyricYCenters
                    prevLyricMaxLineW = lyricMaxLineW
                    prevAvgLineStep = avgLineStep
                    prevSpringY = springY
                    prevLyricsAlpha = lyricsAlpha
                    isCrossfading = true
                    crossfadeProgress = 0f
                    crossfadeStartNanos = 0L
                }

                val hadActive = activeState != null
                activeState = state
                if (state?.processedArt != null) {
                    auraEngine.seedFromMusicArt(state.processedArt, state.trackKey)
                } else if (hadActive && state == null) {
                    auraEngine.beginSongSoulRelease()
                }
                updateTiltSensor()
                val nowHasLyrics = (state?.showLyrics == true && state.lyrics.isNotEmpty())
                if (!prevHadLyrics && nowHasLyrics) {
                    lyricsAlpha = 0f
                    lyricsAlphaVel = 0f
                }
                targetLyricsAlpha = if (nowHasLyrics) 1f else 0f
                targetEqAmp = if (state?.isPlaying == true && !isLowBattery) 1f else 0f
                if (prevKey == null && state == null) {
                    lyricsAlpha = 0f
                    eqAmp = 0f
                }
                if (artChanged) {
                    mainHandler.removeCallbacks(deferredColorsRunnable)
                    mainHandler.postDelayed(deferredColorsRunnable, 1000L)
                }
                rebuildLayoutsIfNeeded(force = false)
                if (visible && powerManager.isInteractive) {
                    snapToCurrentPosition(forceHardSnap = (prevKey != newKey || !prevHadLyrics))
                    updateLoopState()
                }
            } catch (_: Throwable) {
            }
            }
        }

        private fun effectiveLyricPosMs(st: ActiveTrackState): Long {
            return (st.currentPositionMs() + lyricsOffsetMs).coerceAtLeast(0L)
        }

        private fun snapToCurrentPosition(forceHardSnap: Boolean = true) {
            val st = activeState ?: return
            if (st.lyrics.isEmpty()) return
            val idx = LrcParser.findLineIndex(st.lyrics, effectiveLyricPosMs(st) + 90L)
            val isLargeSeek = currentLineIndex < 0 || abs(idx - currentLineIndex) > 2
            if (idx in lyricYCenters.indices) {
                currentLineIndex = idx
                targetY = lyricYCenters[idx]
                // Only hard-teleport springY on wake-up, new track, or large scrub; never kill smooth glide on routine heartbeats!
                if (forceHardSnap || isLargeSeek) {
                    springY = targetY
                    springVelocity = 0f
                }
            }
        }

        private fun computeDynamicLyricTextSize(lines: List<LyricLine>, contentW: Int): Float {
            val textLines = lines.filter { !it.isInterlude && it.text.isNotBlank() }
            if (textLines.isEmpty()) return width * 0.072f

            val refSize = width * 0.075f
            lyricMeasurePaint.textSize = refSize
            val widths = textLines.map { lyricMeasurePaint.measureText(it.text) }.sorted()
            val p75Width = widths[((widths.size - 1) * 0.75f).toInt().coerceIn(0, widths.lastIndex)]
            if (p75Width <= 1f) return width * 0.084f

            val hasLongSanskrit = textLines.any { line ->
                line.text.split(' ').any { it.length >= 18 }
            }
            val minFloor = if (hasLongSanskrit) width * 0.054f else width * 0.062f
            val idealSize = refSize * ((contentW * 0.84f) / p75Width)
            return idealSize.coerceIn(minFloor, width * 0.086f)
        }

        private fun hasIndicScript(lines: List<LyricLine>): Boolean {
            for (l in lines) {
                if (l.isInterlude) continue
                for (ch in l.text) {
                    val cp = ch.code
                    // Strictly Devanagari (Hindi/Sanskrit) + Odia (aligned 1-to-1 with LrcLibClient.isAllowedScript)
                    if (cp in 0x0900..0x097F || cp in 0x0B00..0x0B7F) return true
                }
            }
            return false
        }

        private fun rebuildLayoutsIfNeeded(force: Boolean) {
            val st = activeState
            if (st == null || st.lyrics.isEmpty()) {
                centeredLayouts = emptyList()
                lyricYCenters = FloatArray(0)
                lyricMaxLineW = FloatArray(0)
                measuredTrackKey = null
                measuredLyricsRef = null
                return
            }
            if (!force && measuredTrackKey == st.trackKey && measuredLyricsRef === st.lyrics) return
            measuredTrackKey = st.trackKey
            measuredLyricsRef = st.lyrics

            val indic = hasIndicScript(st.lyrics)
            currentLyricComposition = selectLyricComposition(st, currentClassicalMood, indic)
            val isEditorial = (currentLyricComposition == LyricComposition.EDITORIAL_MARGIN)
            val isSwiss = (currentLyricComposition == LyricComposition.SWISS_TIMECODE)
            val isTypewriter = (currentLyricComposition == LyricComposition.TYPEWRITER_NOTEBOOK)
            val isStaircase = (currentLyricComposition == LyricComposition.ARCHITECTURAL_STAIRCASE)
            val isDropCap = (currentLyricComposition == LyricComposition.BOOK_DROP_CAP)
            val isRightSpine = (currentLyricComposition == LyricComposition.RIGHT_SPINE_MAGAZINE)
            val isLeftAligned = isEditorial || isSwiss || isTypewriter || isStaircase || isDropCap
            val isMonolith = (currentLyricComposition == LyricComposition.MONOLITH_FOCUS)
            val isCinemaSub = (currentLyricComposition == LyricComposition.CINEMA_SUBTITLES)
            val isSacred = (currentLyricComposition == LyricComposition.SACRED_MANUSCRIPT || currentLyricComposition == LyricComposition.EPIC_VERSE)
            val isCalligraphy = (currentLyricComposition == LyricComposition.CALLIGRAPHIC_POETRY)
            val nonInterlude = st.lyrics.filter { !it.isInterlude && it.text.isNotBlank() }
            val avgLineLen = if (nonInterlude.isNotEmpty()) {
                nonInterlude.sumOf { it.text.length }.toFloat() / nonInterlude.size
            } else 30f
            val isPoeticShort = avgLineLen <= 34f
            val hFont = (st.trackKey.hashCode() and 0x7FFFFFFF) % 100
            val indicLiterary = isSacred ||
                currentLyricComposition == LyricComposition.CASCADING_STANZA ||
                currentLyricComposition == LyricComposition.WATERLINE_MIRROR ||
                currentLyricComposition == LyricComposition.COUPLET_PROGRESS ||
                currentLyricComposition == LyricComposition.RIBBON_WAVE ||
                currentLyricComposition == LyricComposition.BOOK_DROP_CAP ||
                currentLyricComposition == LyricComposition.CENTER_OUT_BLOOM
            val indicAiry = isCinemaSub || isStaircase ||
                currentLyricComposition == LyricComposition.WHISPER_ECHO_DOUBLE ||
                currentLyricComposition == LyricComposition.CINEMA_HORIZON_RAILS
            val chosenTypeface = when {
                indic -> when {
                    indicLiterary -> fontDevanagariSerif
                    indicAiry -> fontIndicLight
                    else -> fontIndicSans
                }
                currentLyricComposition == LyricComposition.EDITORIAL_MARGIN -> fontModernSansBold
                currentLyricComposition == LyricComposition.MONOLITH_FOCUS -> fontCondensedBold
                currentLyricComposition == LyricComposition.GHOST_ECHO -> fontModernSansBold
                currentLyricComposition == LyricComposition.SWISS_TIMECODE -> fontModernSansBold
                currentLyricComposition == LyricComposition.DUET_DIALOGUE -> fontModernSansBold
                currentLyricComposition == LyricComposition.KINETIC_SPOTLIGHT -> fontModernSansHeavy
                currentLyricComposition == LyricComposition.CASCADING_STANZA -> fontBookSerif
                currentLyricComposition == LyricComposition.NEON_HOLLOW -> fontModernSansHeavy
                currentLyricComposition == LyricComposition.CINEMA_SUBTITLES -> fontModernSansLight
                currentLyricComposition == LyricComposition.POSTER_STACK -> fontCondensedBold
                currentLyricComposition == LyricComposition.WATERLINE_MIRROR -> fontClassicalSerif
                currentLyricComposition == LyricComposition.TYPEWRITER_NOTEBOOK -> fontMonospaceBold
                currentLyricComposition == LyricComposition.RIGHT_SPINE_MAGAZINE -> fontModernSansBold
                currentLyricComposition == LyricComposition.COUPLET_PROGRESS -> fontEditorialItalic
                currentLyricComposition == LyricComposition.RIBBON_WAVE -> when {
                    isPoeticShort && hFont % 2 == 0 -> fontHandwrittenBold
                    isPoeticShort -> fontCalligraphyScript
                    else -> fontBookSerif
                }
                currentLyricComposition == LyricComposition.SPLIT_CHROMA_FOIL -> fontDisplaySwash
                currentLyricComposition == LyricComposition.WORD_AIR_REVEAL -> fontModernSansBold
                currentLyricComposition == LyricComposition.CENTER_OUT_BLOOM -> fontClassicalSerif
                currentLyricComposition == LyricComposition.SINGLE_WORD_PULSE -> fontModernSansHeavy
                currentLyricComposition == LyricComposition.ARCHITECTURAL_STAIRCASE -> fontCondensedLight
                currentLyricComposition == LyricComposition.WHISPER_ECHO_DOUBLE -> fontUltraThin
                currentLyricComposition == LyricComposition.BOOK_DROP_CAP -> fontEditorialBoldItalic
                currentLyricComposition == LyricComposition.CINEMA_HORIZON_RAILS -> fontCondensedLight
                isSacred || currentLyricComposition == LyricComposition.GOLDEN_ARCHWAY_POETRY -> fontClassicalSerif
                isCalligraphy -> fontCalligraphyScript
                else -> fontModernSansBold
            }
            val letterTrack = when {
                indic -> 0f // Never break Indic conjunct ligatures with letter-spacing
                isCinemaSub -> 0.08f
                currentLyricComposition == LyricComposition.CINEMA_HORIZON_RAILS -> 0.07f
                currentLyricComposition == LyricComposition.CENTER_OUT_BLOOM -> 0.05f
                currentLyricComposition == LyricComposition.WHISPER_ECHO_DOUBLE -> 0.05f
                isStaircase -> 0.04f
                currentLyricComposition == LyricComposition.POSTER_STACK -> 0.03f
                isTypewriter -> 0.02f
                else -> 0f
            }
            activeLyricPaint.textSkewX = 0f
            lyricMeasurePaint.textSkewX = 0f
            activeLyricPaint.letterSpacing = letterTrack
            lyricMeasurePaint.letterSpacing = letterTrack
            activeLyricPaint.typeface = chosenTypeface
            lyricMeasurePaint.typeface = chosenTypeface
            val contentW = (width * when {
                isStaircase -> 0.64f
                isDropCap -> 0.70f
                isSwiss -> 0.72f
                isRightSpine -> 0.74f
                isEditorial || isTypewriter -> 0.76f
                currentLyricComposition == LyricComposition.DUET_DIALOGUE -> 0.74f
                isCinemaSub -> 0.86f
                else -> 0.88f
            }).toInt().coerceAtLeast(220)
            val sizeBoost = when {
                isMonolith -> 1.14f
                isCinemaSub -> 0.84f
                isTypewriter -> 0.86f
                chosenTypeface === fontHandwrittenBold || chosenTypeface === fontCalligraphyScript -> 1.12f
                isSacred -> 1.04f
                isLeftAligned || isRightSpine -> 0.96f
                currentLyricComposition == LyricComposition.CASCADING_STANZA -> 1.04f
                !indic -> 1.02f
                else -> 1.0f
            }
            val maxFontCap = if (isMonolith) width * 0.106f else width * 0.094f
            val dynSize = (computeDynamicLyricTextSize(st.lyrics, contentW) * sizeBoost).coerceAtMost(maxFontCap)
            activeLyricPaint.textSize = dynSize
            val needsPhoneticRoom = auraConfig.phoneticRomanization && indic
            val lineGap = dynSize * when {
                needsPhoneticRoom -> 0.92f
                currentLyricComposition == LyricComposition.COUPLET_PROGRESS -> 0.98f
                currentLyricComposition == LyricComposition.WATERLINE_MIRROR -> 0.96f
                isSacred -> 0.84f
                isMonolith -> 0.82f
                indic -> 0.72f
                else -> 0.62f
            }
            val lineSpacingMult = when {
                isSacred -> 1.18f
                indic -> 1.12f
                else -> 1.06f
            }
            val layoutAlign = when {
                isLeftAligned -> Layout.Alignment.ALIGN_NORMAL
                isRightSpine -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_CENTER
            }

            centeredLayouts = st.lyrics.map { line ->
                StaticLayout.Builder.obtain(line.text, 0, line.text.length, activeLyricPaint, contentW)
                    .setAlignment(layoutAlign)
                    .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
                    .setLineSpacing(if (indic || isSacred) 6f else 4f, lineSpacingMult)
                    .setIncludePad(true)
                    .setMaxLines(3)
                    .build()
            }

            lyricMaxLineW = FloatArray(centeredLayouts.size) { i ->
                val l = centeredLayouts[i]
                (0 until l.lineCount).maxOfOrNull { l.getLineWidth(it) } ?: 0f
            }
            lyricIsRefrain = detectRefrainLines(st.lyrics)
            lyricWords = Array(st.lyrics.size) { idx ->
                val raw = st.lyrics[idx].text.trim()
                if (raw.isEmpty() || st.lyrics[idx].isInterlude) emptyArray()
                else raw.split(' ').filter { it.isNotEmpty() }.toTypedArray()
            }
            lyricYCenters = computeYCenters(centeredLayouts, lineGap)
            avgLineStep = if (lyricYCenters.size >= 2) {
                ((lyricYCenters.last() - lyricYCenters.first()) / (lyricYCenters.size - 1)).coerceAtLeast(width * 0.13f)
            } else {
                width * 0.15f
            }
        }

        private fun selectLyricComposition(
            st: ActiveTrackState,
            mood: ClassicalMood,
            indic: Boolean
        ): LyricComposition {
            // 1. Respect explicit user style pin from Settings -> Lyric Design
            when (auraConfig.lyricStylePref) {
                LyricStylePref.EDITORIAL_MARGIN -> return LyricComposition.EDITORIAL_MARGIN
                LyricStylePref.MONOLITH_FOCUS -> return LyricComposition.MONOLITH_FOCUS
                LyricStylePref.GHOST_ECHO -> return LyricComposition.GHOST_ECHO
                LyricStylePref.SWISS_TIMECODE -> return LyricComposition.SWISS_TIMECODE
                LyricStylePref.DUET_DIALOGUE -> return LyricComposition.DUET_DIALOGUE
                LyricStylePref.KINETIC_SPOTLIGHT -> return LyricComposition.KINETIC_SPOTLIGHT
                LyricStylePref.CASCADING_STANZA -> return LyricComposition.CASCADING_STANZA
                LyricStylePref.SACRED_MANUSCRIPT -> return LyricComposition.SACRED_MANUSCRIPT
                LyricStylePref.NEON_HOLLOW -> return LyricComposition.NEON_HOLLOW
                LyricStylePref.CINEMA_SUBTITLES -> return LyricComposition.CINEMA_SUBTITLES
                LyricStylePref.POSTER_STACK -> return LyricComposition.POSTER_STACK
                LyricStylePref.WATERLINE_MIRROR -> return LyricComposition.WATERLINE_MIRROR
                LyricStylePref.TYPEWRITER_NOTEBOOK -> return LyricComposition.TYPEWRITER_NOTEBOOK
                LyricStylePref.RIGHT_SPINE_MAGAZINE -> return LyricComposition.RIGHT_SPINE_MAGAZINE
                LyricStylePref.COUPLET_PROGRESS -> return LyricComposition.COUPLET_PROGRESS
                LyricStylePref.RIBBON_WAVE -> return LyricComposition.RIBBON_WAVE
                LyricStylePref.SPLIT_CHROMA_FOIL -> return LyricComposition.SPLIT_CHROMA_FOIL
                LyricStylePref.WORD_AIR_REVEAL -> return LyricComposition.WORD_AIR_REVEAL
                LyricStylePref.CENTER_OUT_BLOOM -> return LyricComposition.CENTER_OUT_BLOOM
                LyricStylePref.SINGLE_WORD_PULSE -> return LyricComposition.SINGLE_WORD_PULSE
                LyricStylePref.ARCHITECTURAL_STAIRCASE -> return LyricComposition.ARCHITECTURAL_STAIRCASE
                LyricStylePref.WHISPER_ECHO_DOUBLE -> return LyricComposition.WHISPER_ECHO_DOUBLE
                LyricStylePref.BOOK_DROP_CAP -> return LyricComposition.BOOK_DROP_CAP
                LyricStylePref.CINEMA_HORIZON_RAILS -> return LyricComposition.CINEMA_HORIZON_RAILS
                LyricStylePref.AUTO_ROTATE -> {}
            }

            // Keep style stable during layout rebuilds for the exact same song
            if (st.trackKey == lastStylePickedTrackKey) {
                return currentLyricComposition
            }

            val hay = "${st.title} ${st.artist}".lowercase(Locale.US)
            val h = (st.trackKey.hashCode() and 0x7FFFFFFF)

            // 2. Pure Sanskrit Mantras, Stotrams, Chalisa, Aarti -> Sacred Manuscript (or Epic Verse for Tandav/Rudra)
            val picked: LyricComposition = if (
                hay.contains("tandav") || hay.contains("rudra") || hay.contains("kalabhairav") ||
                hay.contains("mahakal") || hay.contains("mahadev") || hay.contains("mahishasura") ||
                hay.contains("shiv stotram") || hay.contains("narasimha")
            ) {
                LyricComposition.EPIC_VERSE
            } else if (
                mood.style == InstrumentalStyle.SANSKRIT_DEVOTIONAL ||
                (indic && (hay.contains("mantra") || hay.contains("stotram") || hay.contains("chalisa") ||
                    hay.contains("aarti") || hay.contains("ashtakam") || hay.contains("shloka") ||
                    hay.contains("jagannath")))
            ) {
                LyricComposition.SACRED_MANUSCRIPT
            } else {
                // 3. BeatWall v26.8 — Strict Anti-Repeat Rotation across 15 Distinct Upright Typography Designs
                val showcasePool = listOf(
                    LyricComposition.EDITORIAL_MARGIN,
                    LyricComposition.MONOLITH_FOCUS,
                    LyricComposition.GHOST_ECHO,
                    LyricComposition.SWISS_TIMECODE,
                    LyricComposition.DUET_DIALOGUE,
                    LyricComposition.KINETIC_SPOTLIGHT,
                    LyricComposition.CASCADING_STANZA,
                    LyricComposition.NEON_HOLLOW,
                    LyricComposition.CINEMA_SUBTITLES,
                    LyricComposition.POSTER_STACK,
                    LyricComposition.WATERLINE_MIRROR,
                    LyricComposition.TYPEWRITER_NOTEBOOK,
                    LyricComposition.RIGHT_SPINE_MAGAZINE,
                    LyricComposition.COUPLET_PROGRESS,
                    LyricComposition.RIBBON_WAVE,
                    LyricComposition.SPLIT_CHROMA_FOIL,
                    LyricComposition.WORD_AIR_REVEAL,
                    LyricComposition.CENTER_OUT_BLOOM,
                    LyricComposition.SINGLE_WORD_PULSE,
                    LyricComposition.ARCHITECTURAL_STAIRCASE,
                    LyricComposition.WHISPER_ECHO_DOUBLE,
                    LyricComposition.BOOK_DROP_CAP,
                    LyricComposition.CINEMA_HORIZON_RAILS
                )
                val freshCandidates = showcasePool.filter { it !in recentLyricStyles }
                val pool = if (freshCandidates.isNotEmpty()) freshCandidates else showcasePool
                pool[(h + recentLyricStyles.size) % pool.size]
            }

            lastStylePickedTrackKey = st.trackKey
            recentLyricStyles.addLast(picked)
            while (recentLyricStyles.size > 7) {
                recentLyricStyles.removeFirst()
            }
            return picked
        }

        private fun detectRefrainLines(lines: List<LyricLine>): BooleanArray {
            // BeatWall v23.9 — Confident Local Refrain / Mukhda Detector (zero external APIs)
            val n = lines.size
            val result = BooleanArray(n)
            if (n < 6) return result
            val norms = Array(n) { i ->
                if (lines[i].isInterlude) "" else buildString {
                    for (ch in lines[i].text.lowercase(Locale.US)) {
                        if (ch.isLetterOrDigit()) append(ch)
                    }
                }
            }
            val counts = HashMap<String, Int>(n)
            var nonEmptyCount = 0
            for (norm in norms) {
                if (norm.length >= 10) {
                    nonEmptyCount++
                    counts[norm] = (counts[norm] ?: 0) + 1
                }
            }
            if (nonEmptyCount < 5) return result
            var repeatedCount = 0
            for (i in 0 until n) {
                val norm = norms[i]
                if (norm.length >= 10 && (counts[norm] ?: 0) >= 2) {
                    result[i] = true
                    repeatedCount++
                }
            }
            // Guard: if >65% of the track is identical (e.g. single-line chant loop), skip bloom so it stays calm
            if (repeatedCount * 100 > nonEmptyCount * 65) {
                result.fill(false)
            }
            return result
        }

        private fun computeYCenters(layouts: List<StaticLayout>, gap: Float): FloatArray {
            val centers = FloatArray(layouts.size)
            var y = 0f
            for (i in layouts.indices) {
                val h = layouts[i].height.toFloat()
                if (i == 0) {
                    centers[i] = 0f
                    y = h / 2f + gap
                } else {
                    centers[i] = y + h / 2f
                    y += h + gap
                }
            }
            return centers
        }

        private fun needsAnimation(): Boolean {
            refreshSystemStatesIfNeeded()
            if (!visible || !surfaceReady || !cachedInteractive) return false
            // Pillar 1 (One UI 9 Butter): Yield GPU immediately whenever One UI zooms or blurs
            if (wallpaperZoom > 0.01f && !isCrossfading) return false
            val isAuraIdle = activeState == null && auraConfig.mode == WallpaperMode.AURA
            val targetLock = if (cachedKeyguardLocked) 1f else 0f
            if (abs(targetLock - lockBlend) > 0.005f || abs(lockVel) > 0.01f) return true
            if (isCrossfading) return true
            if (deviceSense.hasActivePulse()) return true
            if (isAuraIdle && auraEngine.isActivelyAnimatingExtra()) return true
            if (abs(targetLyricsAlpha - lyricsAlpha) > 0.005f || abs(lyricsAlphaVel) > 0.01f) return true
            if (abs(targetEqAmp - eqAmp) > 0.005f || abs(eqVel) > 0.01f) return true
            if (isLowBattery) return false
            val st = activeState
            if (st != null && !st.isPlaying) {
                if (proceduralAnimator.isCoasting() || studioOmega > 0.002) return true
                if (st.isGracefullyPaused() && pauseMeltAlpha > 0.01f) return true
                // True 0-FPS pause sleep: wake once when pause grace window expires instead of spinning GPU
                if (!st.isGracefullyPaused() && st.pausedSinceMs > 0L) {
                    if (!pauseMeltWakeScheduled) {
                        val elapsed = android.os.SystemClock.elapsedRealtime() - st.pausedSinceMs
                        val waitMs = (12_000L - elapsed).coerceIn(500L, 12_000L)
                        pauseMeltWakeScheduled = true
                        renderHandler.removeCallbacks(pauseMeltWakeRunnable)
                        renderHandler.postDelayed(pauseMeltWakeRunnable, waitMs)
                    }
                    return false
                }
                return false
            }
            if (proceduralAnimator.isCoasting() || studioOmega > 0.002) return true
            if (deviceSense.isZenDnd && st == null) return false
            if (isAuraIdle) {
                val isLockNow = cachedKeyguardLocked
                return auraEngine.isWeatherActive(cachedWeather, getSkySnapshot(isLockNow), isLockNow)
            }
            return true
        }

        private fun isHighRateNeeded(): Boolean {
            if (isLowBattery || deviceSense.isHot || deviceSense.isWarm || cachedThermalWarm || cachedThermalThrottled) return false
            if (isCrossfading || deviceSense.hasActivePulse()) return true
            val targetLock = if (cachedKeyguardLocked) 1f else 0f
            if (abs(targetLock - lockBlend) > 0.005f || abs(lockVel) > 0.01f) return true
            if (abs(targetLyricsAlpha - lyricsAlpha) > 0.005f || abs(lyricsAlphaVel) > 0.01f) return true
            if (abs(targetEqAmp - eqAmp) > 0.005f || abs(eqVel) > 0.01f) return true
            val st = activeState
            if (st != null && st.isPlaying) {
                // True 60-FPS cool steady playback; burst to 120 Hz ONLY during active lyric scroll glide!
                val lyricScrolling = st.lyrics.isNotEmpty() && st.showLyrics &&
                    (abs(targetY - springY) > 1.5f || abs(springVelocity) > 2.0f)
                return lyricScrolling
            }
            if (st == null && auraConfig.mode == WallpaperMode.AURA) {
                // Instant 120 Hz during home-page swipes, charging ripple, or palette shuffle;
                // cool ~32 fps during calm steady Home/Lock idle (cuts GPU heat by ~4x!).
                return auraEngine.isGestureActive(targetPageOffset) || auraEngine.isActivelyAnimatingExtra()
            }

            // Living Biomes calm idle also benefits from cool ~32 fps when no gesture is active
            return false
        }

        private fun preferredHighFrameRate(): Float {
            cachedPreferredHighFrameRate?.let { return it }
            // Avoid hard-coding 120Hz on devices whose display tops out at 60Hz
            // or 90Hz. Cache the display-mode query; do not enumerate modes per frame.
            val rate = try {
                val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                wm.defaultDisplay.supportedModes.maxOfOrNull { it.refreshRate }?.coerceAtLeast(60f) ?: 60f
            } catch (_: Exception) {
                60f
            }
            cachedPreferredHighFrameRate = rate
            return rate
        }

        private fun targetFrameRate(): Float {
            if (!needsAnimation()) return 0f
            // Never down-vote SurfaceFlinger to 30f (which pulls One UI off 120Hz);
            // return preferredHighFrameRate() when active or 0f ("no preference") otherwise.
            return if (isHighRateNeeded()) preferredHighFrameRate() else 0f
        }

        private fun scheduleNextFrame() {
            if (!visible || !surfaceReady || !powerManager.isInteractive) return
            // If a low-rate timer is waiting and the workload becomes active,
            // cancel the timer and resume on the next display vsync immediately.
            if (isHighRateNeeded() && lowRateCallbackPending) {
                renderHandler.removeCallbacks(lowRateFrameRunnable)
                lowRateCallbackPending = false
                frameScheduled = false
            }
            if (!frameScheduled) {
                frameScheduled = true
                lastFrameNanos = 0L
                choreographer.postFrameCallback(this)
            }
        }

        private fun drawSingleStaticFrame() {
            if (!visible || !surfaceReady || width <= 0 || height <= 0) return
            try {
                // Snap lockBlend immediately on wake/unlock so music lyrics never flash 1 frame at Lock Screen height
                val targetLock = if (keyguardManager.isKeyguardLocked) 1f else 0f
                if (abs(targetLock - lockBlend) > 0.05f) {
                    lockBlend = targetLock
                    lockVel = 0f
                }
                drawFrame(System.nanoTime())
            } catch (_: Throwable) {
            }
        }

        private fun updateLoopState() {
            if (needsAnimation()) {
                scheduleNextFrame()
            } else {
                stopLoop()
            }
        }

        private fun stopLoop() {
            if (lastReactorWanted) {
                lastReactorWanted = false
                beatReactor.setActive(false)
                AmbientSoundscapeEngine.stop()
            }
            frameScheduled = false
            lowRateCallbackPending = false
            choreographer.removeFrameCallback(this)
            renderHandler.removeCallbacks(lowRateFrameRunnable)
            if (pauseMeltWakeScheduled) {
                pauseMeltWakeScheduled = false
                renderHandler.removeCallbacks(pauseMeltWakeRunnable)
            }
        }

        private fun setSurfaceFrameRate(hz: Float) {
            if (currentRequestedHz == hz || !surfaceReady) return
            try {
                val surface = surfaceHolder.surface ?: return
                if (!surface.isValid) return
                surface.setFrameRate(
                    hz,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                )
                currentRequestedHz = hz
            } catch (_: Exception) {
            }
        }

        override fun doFrame(frameTimeNanos: Long) {
            frameScheduled = false
            refreshSystemStatesIfNeeded()
            if (!visible || !surfaceReady || !cachedInteractive) {
                return
            }

            try {
                val dtSec = if (lastFrameNanos == 0L) {
                    1f / 120f
                } else {
                    ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                }
                lastFrameNanos = frameTimeNanos

                if (isCrossfading) {
                    val durSec = (crossfadeDurationNanos / 1_000_000_000f).coerceAtLeast(0.35f)
                    crossfadeProgress = (crossfadeProgress + dtSec / durSec).coerceIn(0f, 1f)
                    if (crossfadeProgress >= 1f) {
                        isCrossfading = false
                        prevState = null
                        prevCenteredLayouts = emptyList()
                        prevLyricYCenters = FloatArray(0)
                        prevLyricMaxLineW = FloatArray(0)
                        prevLyricIsRefrain = BooleanArray(0)
                        prevLyricWords = emptyArray()
                    }
                }

                // Critically-damped springs (zero hard stops on Lock<->Home, Play<->Pause, Lyrics)
                val alphaDiff = targetLyricsAlpha - lyricsAlpha
                if (abs(alphaDiff) > 0.003f || abs(lyricsAlphaVel) > 0.01f) {
                    val wL = 11.0f
                    val accL = wL * wL * alphaDiff - 2f * wL * lyricsAlphaVel
                    lyricsAlphaVel += accL * dtSec
                    lyricsAlpha = (lyricsAlpha + lyricsAlphaVel * dtSec).coerceIn(0f, 1f)
                } else {
                    lyricsAlpha = targetLyricsAlpha
                    lyricsAlphaVel = 0f
                }

                val targetLock = if (cachedKeyguardLocked) 1f else 0f
                val lockDiff = targetLock - lockBlend
                if (abs(lockDiff) > 0.003f || abs(lockVel) > 0.01f) {
                    val wK = 5.5f
                    val accK = wK * wK * lockDiff - 2f * wK * lockVel
                    lockVel += accK * dtSec
                    lockBlend = (lockBlend + lockVel * dtSec).coerceIn(0f, 1f)
                } else {
                    lockBlend = targetLock
                    lockVel = 0f
                }

                targetEqAmp = if (activeState?.isPlaying == true && !isLowBattery) 1f else 0f
                val eqDiff = targetEqAmp - eqAmp
                if (abs(eqDiff) > 0.003f || abs(eqVel) > 0.01f) {
                    val wE = 12.0f
                    val accE = wE * wE * eqDiff - 2f * wE * eqVel
                    eqVel += accE * dtSec
                    eqAmp = (eqAmp + eqVel * dtSec).coerceIn(0f, 1f)
                } else {
                    eqAmp = targetEqAmp
                    eqVel = 0f
                }

                // Smooth launcher zoom interpolation (zero hitch on app launch / shade pull)
                if (abs(wallpaperZoom - smoothZoom) > 0.002f) {
                    val zBlend = 1f - kotlin.math.exp(-dtSec * 14f)
                    smoothZoom += (wallpaperZoom - smoothZoom) * zBlend
                } else {
                    smoothZoom = wallpaperZoom
                }

                // Step Luminous Aura fluid shader when idle or crossfading to/from idle
                if (auraConfig.mode == WallpaperMode.AURA && (activeState == null || prevState == null || activeState?.processedArt == null)) {
                    val isLockNow = cachedKeyguardLocked
                    auraEngine.step(dtSec, auraConfig, targetPageOffset, rawTiltX, rawTiltY, smoothZoom, cachedWeather, getSkySnapshot(isLockNow), isLockNow)
                }

                // Step S23 Ultra Smart Sense, damped 3D glass tilt, touch sparks, and Graceful Pause Melt
                deviceSense.step(dtSec, smartSenseEnabled)
                val tiltK = (dtSec * 5.0f).coerceAtMost(1f)
                smoothTiltX += (rawTiltX - smoothTiltX) * tiltK
                smoothTiltY += (rawTiltY - smoothTiltY) * tiltK

                // Momentum & friction phase integrators for music physics + NotebookLM studio
                val stNow = activeState
                val targetPauseMelt = when {
                    stNow == null -> 1f
                    stNow.isPlaying -> 1f
                    stNow.isGracefullyPaused() -> 0f
                    else -> 1f
                }
                pauseMeltAlpha += (targetPauseMelt - pauseMeltAlpha) * (dtSec * 2.8f).coerceAtMost(1f)
                if (abs(pauseMeltAlpha - targetPauseMelt) < 0.005f) pauseMeltAlpha = targetPauseMelt

                val musicPlayingNow = stNow != null && stNow.isPlaying && !isLowBattery
                val wantReactor = visible && surfaceReady && cachedInteractive && musicPlayingNow && !deviceSense.isHot && !cachedThermalThrottled
                if (wantReactor != lastReactorWanted || wantReactor) {
                    lastReactorWanted = wantReactor
                    beatReactor.setActive(wantReactor)
                }
                beatReactor.step(dtSec, musicPlayingNow)
                // BeatWall v26.6: Optional Beat-Aware Micro-Haptics (S23 Ultra linear motor pulse on strong kick)
                if (auraConfig.beatHaptics && musicPlayingNow && visible && !cachedKeyguardLocked &&
                    !deviceSense.isZenDnd && !deviceSense.isHot && beatReactor.beatHit * beatReactor.liveMix > 0.78f
                ) {
                    val nowHMs = SystemClock.elapsedRealtime()
                    if (nowHMs - lastBeatHapticMs >= 280L) {
                        lastBeatHapticMs = nowHMs
                        try {
                            val vib = getSystemService(Vibrator::class.java)
                            if (vib != null && vib.hasVibrator()) {
                                vib.vibrate(VibrationEffect.createOneShot(10L, 28))
                            }
                        } catch (_: Throwable) {}
                    }
                }
                // BeatWall v26.6: Buds-only Ambient Soundscape sync (throttled to every 1.2s)
                val nowSsMs = SystemClock.elapsedRealtime()
                if (nowSsMs - lastSoundscapeSyncMs >= 1_200L) {
                    lastSoundscapeSyncMs = nowSsMs
                    AmbientSoundscapeEngine.syncState(
                        applicationContext,
                        enabled = auraConfig.ambientSoundscape && !deviceSense.isZenDnd,
                        visible = visible && cachedInteractive,
                        musicPlaying = stNow != null && stNow.isPlaying
                    )
                }
                stepLiveNotation(dtSec, musicPlayingNow)
                stepRisingGoldenNotes(dtSec, musicPlayingNow)
                val isFocusNow = stNow != null && stNow.lyrics.isEmpty() &&
                    stNow.durationMs >= 20L * 60L * 1000L &&
                    stNow.packageName == "com.android.chrome"
                val targetMusicOmega = if (stNow != null && stNow.isPlaying && !isLowBattery) {
                    if (isFocusNow) 0.35 else (0.85 * lyricPaceScale * (1.0 - 0.25 * gapRelaxFactor))
                } else 0.0
                proceduralAnimator.stepPhysics(dtSec, targetMusicOmega)

                val targetStudioOmega = if (stNow != null && stNow.isPlaying && !isLowBattery) {
                    if (isFocusNow) 0.45 else 1.0
                } else 0.0
                val stTau = if (targetStudioOmega > studioOmega) 0.45 else 0.65
                studioOmega += (targetStudioOmega - studioOmega) * (1.0 - kotlin.math.exp(-dtSec.toDouble() / stTau))
                if (abs(studioOmega) < 0.0005 && targetStudioOmega == 0.0) studioOmega = 0.0
                studioPhase += studioOmega * dtSec.toDouble()
                val targetSwell = if (activeState?.isPlaying == true) {
                    val rawEnergy = (0.28f + beatReactor.overall * 0.72f).coerceIn(0.22f, 1.0f)
                    0.35f + (rawEnergy - 0.35f) * beatReactor.liveMix
                } else 0.08f
                val swellAlpha = (1f - kotlin.math.exp((-dtSec * 0.85f).toDouble()).toFloat()).coerceIn(0.01f, 0.25f)
                calmSwell += (targetSwell - calmSwell) * swellAlpha
                val playingNow = activeState?.isPlaying == true
                val targetBass = if (playingNow) {
                    val rb = (0.20f + beatReactor.bass * 0.80f).coerceIn(0.16f, 1.0f)
                    0.30f + (rb - 0.30f) * beatReactor.liveMix
                } else 0.08f
                val targetTreble = if (playingNow) {
                    val rt = (0.18f + beatReactor.treble * 0.82f).coerceIn(0.14f, 1.0f)
                    0.26f + (rt - 0.26f) * beatReactor.liveMix
                } else 0.08f
                calmBass += (targetBass - calmBass) * swellAlpha
                calmTreble += (targetTreble - calmTreble) * swellAlpha
                // Weightless motes drift gently while playing and settle into stillness on pause
                val dndPace = if (deviceSense.isZenDnd) 0.48 else 1.0
                motePhase += dtSec.toDouble() * (0.04 + 0.96 * eqAmp.toDouble()) * dndPace
                val targetVocalBlend = if (isVocalLineActive(activeState)) 1f else 0f
                val vAlpha = (1f - kotlin.math.exp((-dtSec * 2.4f).toDouble()).toFloat()).coerceIn(0.02f, 0.35f)
                vocalStageBlend += (targetVocalBlend - vocalStageBlend) * vAlpha

                // BeatWall v25.2 — Retired still-water ripple stepping removed for clean zero-overhead frame loop

                val st = activeState
                if (st != null && st.lyrics.isNotEmpty() && st.showLyrics && lyricYCenters.isNotEmpty()) {
                    val newIdx = LrcParser.findLineIndex(st.lyrics, effectiveLyricPosMs(st) + 90L)
                    if (newIdx != currentLineIndex) {
                        currentLineIndex = newIdx
                        targetY = if (newIdx in lyricYCenters.indices) lyricYCenters[newIdx] else 0f
                    }

                    // Critically-damped 120Hz crisp glide (~550ms — stays locked to the vocal beat)
                    val diff = targetY - springY
                    if (abs(diff) > 0.20f || abs(springVelocity) > 0.4f) {
                        val omega = 5.4f
                        val accel = omega * omega * diff - 2f * omega * springVelocity
                        springVelocity += accel * dtSec
                        springY += springVelocity * dtSec
                    } else {
                        springY = targetY
                        springVelocity = 0f
                    }
                }

                val highRate = isHighRateNeeded()
                // v16.0 Ultra-Cool adaptive pacing:
                // - Calm Luminous Aura idle: ~24 fps (41 ms) — liquid smooth for soft volumetric silk, ~25% cooler than v12.6
                // - Calm Living Biomes idle: ~20 fps (50 ms) — cuts vector landscape CPU/GPU battery draw by ~40%
                // - Gestures, swipes, Lock<->Home, App<->Home, Music & Lyrics: instant native 120 Hz!
                // Pillar 3: Never toggle surface.setFrameRate(120f <-> 0f); let Samsung One UI & LTPO stay in full control!
                val isNightCalm = (cachedHourOfDay >= 23 || cachedHourOfDay < 5)
                val idleGapMs = when {
                    activeState?.isPlaying == true -> when {
                        deviceSense.isHot -> 33L                                  // 30 fps thermal protection
                        cachedThermalThrottled || deviceSense.isWarm -> 22L       // 45 fps thermal governor
                        isNightCalm && lyricsAlpha < 0.05f -> 22L                 // 45 fps serene late-night ambient
                        else -> 16L                                               // Smooth 60 fps steady music (120 Hz on active lyric glide)
                    }
                    activeState != null && !activeState!!.isPlaying -> 33L        // 30 fps calm paused state
                    deviceSense.isWarm || cachedThermalThrottled -> 50L
                    activeState == null && auraConfig.mode == WallpaperMode.BIOMES -> 50L
                    else -> 41L
                }
                val isMusicPlaying = (activeState?.isPlaying == true)
                val isLyricActiveVsync = isMusicPlaying &&
                    activeState?.lyrics?.isNotEmpty() == true &&
                    activeState?.showLyrics == true &&
                    !isLowBattery && !deviceSense.isHot && !deviceSense.isWarm && !cachedThermalThrottled
                val minFrameGapNanos = idleGapMs * 1_000_000L
                val shouldDrawNow = when {
                    highRate -> true
                    isLyricActiveVsync -> {
                        lyricVsyncParity = !lyricVsyncParity
                        lyricVsyncParity
                    }
                    else -> (frameTimeNanos - lastDrawNanos) >= (minFrameGapNanos - 2_000_000L)
                }
                if (shouldDrawNow) {
                    lastDrawNanos = frameTimeNanos
                    drawFrame(frameTimeNanos)
                }

                if (needsAnimation()) {
                    frameScheduled = true
                    if (highRate || isLyricActiveVsync) {
                        // BeatWall v26.7: Vsync-locked Choreographer for silky 120 Hz scroll glide & exact 60 Hz lyric sweep (zero judder!)
                        choreographer.postFrameCallback(this)
                    } else {
                        // BeatWall v26.2 True Cool-Run: sleep render thread between paced frames (30/24/20 Hz) when idle or warm
                        val delayMs = if (isMusicPlaying) {
                            when {
                                deviceSense.isHot -> 32L
                                cachedThermalThrottled || deviceSense.isWarm -> 23L
                                else -> 16L
                            }
                        } else {
                            idleGapMs
                        }
                        lowRateCallbackPending = true
                        renderHandler.postDelayed(lowRateFrameRunnable, delayMs)
                    }
                }
            } catch (_: Throwable) {
            }
        }

        private fun drawFrame(frameTimeNanos: Long) {
            val holder = surfaceHolder
            val canvas = try {
                holder.lockHardwareCanvas()
            } catch (_: Exception) {
                try { holder.lockCanvas() } catch (_: Exception) { null }
            } ?: return

            try {
                val isLock = cachedKeyguardLocked
                canvas.drawColor(0xFF05060A.toInt())

                if (isCrossfading && crossfadeProgress < 1f) {
                    val t = crossfadeProgress
                    val eased = t * t * t * (10f - 15f * t + 6f * t * t)
                    val switchingTracks = prevState != null && activeState != null && prevState?.trackKey != activeState?.trackKey
                    val prevHeaderAlpha = if (switchingTracks) (1f - (t / 0.42f)).coerceIn(0f, 1f) else (1f - eased)
                    val nextHeaderAlpha = if (switchingTracks) ((t - 0.50f) / 0.50f).coerceIn(0f, 1f) else eased
                    // Zero-dip & zero-ghosting Butter-Melt across all 3 directions:
                    if (prevState == null && activeState != null) {
                        // Gallery -> Music: keep crisp 4K photo solid underneath while Music melts 0% -> 100% on top
                        drawState(canvas, prevState, isLock, 1f, frameTimeNanos, 1f)
                        drawState(canvas, activeState, isLock, eased, frameTimeNanos, nextHeaderAlpha)
                    } else if (prevState != null && activeState == null) {
                        // Music -> Gallery: draw crisp 4K photo solid underneath first, melt old Music out 100% -> 0% on top!
                        drawState(canvas, activeState, isLock, 1f, frameTimeNanos, 1f)
                        drawState(canvas, prevState, isLock, 1f - eased, frameTimeNanos, prevHeaderAlpha)
                    } else {
                        // Song A -> Song B: crisp sequential crossfade (old song clears by 38%, new song blooms cleanly 32%->100%)
                        val prevAlpha = (1f - (t / 0.38f)).coerceIn(0f, 1f)
                        val nextAlpha = ((t - 0.32f) / 0.68f).coerceIn(0f, 1f)
                        if (prevAlpha > 0.01f) {
                            drawState(canvas, prevState, isLock, prevAlpha, frameTimeNanos, prevHeaderAlpha)
                        }
                        if (nextAlpha > 0.01f) {
                            drawState(canvas, activeState, isLock, nextAlpha, frameTimeNanos, nextHeaderAlpha)
                        }
                    }
                } else if (activeState != null && pauseMeltAlpha < 0.995f) {
                    drawState(canvas, null, isLock, 1f, frameTimeNanos, 1f)
                    if (pauseMeltAlpha > 0.01f) {
                        drawState(canvas, activeState, isLock, pauseMeltAlpha, frameTimeNanos, pauseMeltAlpha)
                    }
                } else {
                    drawState(canvas, activeState, isLock, 1f, frameTimeNanos, 1f)
                }
                drawSmartSenseOverlays(canvas, isLock)
            } catch (_: Throwable) {
            } finally {
                try {
                    holder.unlockCanvasAndPost(canvas)
                } catch (_: Exception) {
                }
            }
        }

        private fun drawSmartSenseOverlays(canvas: Canvas, isLock: Boolean) {
            if (!smartSenseEnabled) return

            // 1. Midnight Velvet: silky OLED comfort dimming in pitch-dark rooms or late night
            val velvet = deviceSense.nightVelvet
            if (velvet > 0.02f) {
                val dimA = (velvet * 98f).toInt().coerceIn(0, 108)
                canvas.drawColor(Color.argb(dimA, 4, 5, 10))
            }

            // 2. Ultrasonic Fingerprint Unlock Ripple (blooms upward from S23 Ultra bottom-center sensor)
            val unlockAmt = deviceSense.unlockRipple
            if (unlockAmt > 0.01f && !isLock) {
                val prog = deviceSense.unlockProgress()
                val eased = 1f - (1f - prog) * (1f - prog)
                val fx = width * 0.50f
                val fy = height * 0.855f
                val maxR = width * 0.62f
                val r = density * 24f + maxR * eased
                val a = (unlockAmt * 115f).toInt().coerceIn(0, 120)
                senseRingPaint.color = Color.argb(a, 224, 242, 254)
                senseRingPaint.strokeWidth = density * (3.2f * unlockAmt + 0.8f)
                canvas.drawCircle(fx, fy, r, senseRingPaint)
            }

            // 3. BeatWall v26.6: Beat-Locked Edge Halo (music-only razor-thin OLED rim)
            val stEdge = activeState
            if (auraConfig.edgeHaloEnabled && stEdge != null && stEdge.isPlaying &&
                !deviceSense.isHot && !isLowBattery && beatReactor.liveMix > 0.05f
            ) {
                val pulse = (beatReactor.bass * 0.72f + beatReactor.beatHit * 0.45f) * beatReactor.liveMix
                val haloAlpha = (pulse * 145f).toInt().coerceIn(0, 155)
                if (haloAlpha > 6) {
                    val accent = stEdge.processedArt?.lyricAccentColor ?: 0xFF38BDF8.toInt()
                    edgeHaloPaint.color = (accent and 0x00FFFFFF) or (haloAlpha shl 24)
                    edgeHaloPaint.strokeWidth = density * (2.0f + pulse * 2.8f)
                    val pad = edgeHaloPaint.strokeWidth * 0.5f
                    val corner = density * 34f
                    canvas.drawRoundRect(pad, pad, width - pad, height - pad, corner, corner, edgeHaloPaint)
                }
            }
        }

        private fun drawState(
            canvas: Canvas,
            state: ActiveTrackState?,
            isLock: Boolean,
            alphaFactor: Float,
            frameTimeNanos: Long,
            headerAlphaFactor: Float = alphaFactor
        ) {
            if (alphaFactor <= 0.01f) return
            val masterAlpha = (alphaFactor * 255).toInt().coerceIn(0, 255)
            val timeSec = frameTimeNanos / 1_000_000_000.0

            if (state == null) {
                val sky = getSkySnapshot(isLock)
                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastEnvCacheMs >= 15_000L || lastEnvCacheMs == 0L) {
                    lastEnvCacheMs = nowMs
                    cachedDay = currentDayOfMonth()
                    val prevDoy = LocationStore.getPreviewDayOfYear(applicationContext)
                    cachedDayOfYear = if (prevDoy in 1..366) {
                        prevDoy
                    } else {
                        val cal = Calendar.getInstance()
                        val baseDay = landscapeEngine.shuffledLiveBiomeDay(cal.get(Calendar.YEAR), cal.get(Calendar.DAY_OF_YEAR))
                        if (auraConfig.genreMatchedWorld) {
                            val activePreset = MoodPreset.fromId(SpotifyPrefsStore.getActiveMoodId(applicationContext))
                            val prefBiome = MoodDialMatrix.preferredBiomeForMood(activePreset)
                            if (prefBiome != null) prefBiome.ordinal + 1 else baseDay
                        } else baseDay
                    }
                    val (_, effMin) = effectiveTimeMillisAndMinute()
                    cachedMin = effMin
                    cachedLoc = LocationStore.load(applicationContext)
                    cachedWeather = WeatherClient.getCachedOrRefresh(applicationContext, cachedLoc.lat, cachedLoc.lon)
                }
                if (auraConfig.mode == WallpaperMode.AURA) {
                    val liveBeatMid = if (auraConfig.beatReactiveWeather && activeState?.isPlaying == true) (beatReactor.mid * beatReactor.liveMix) else 0f
                    val liveBeatBass = if (auraConfig.beatReactiveWeather && activeState?.isPlaying == true) (beatReactor.bass * beatReactor.liveMix) else 0f
                    val liveBeatHit = if (auraConfig.beatReactiveWeather && activeState?.isPlaying == true) (beatReactor.beatHit * beatReactor.liveMix) else 0f
                    auraEngine.draw(canvas, width, height, auraConfig, lockBlend, smoothZoom, masterAlpha, cachedWeather, sky, isLock, liveBeatMid, liveBeatBass, liveBeatHit)
                    return
                }
                val weatherState = cachedWeather
                val circ = artProcessor.getCircadianTheme(cachedDay, cachedMin, sky.sunAltDeg, weatherState.humidityPct)
                bmpPaint.alpha = masterAlpha
                backdropRect.set(0f, 0f, width.toFloat(), height.toFloat())
                canvas.drawBitmap(circ.backdrop, null, backdropRect, bmpPaint)
                drawMotherEarthCircadianScene(canvas, circ, sky, weatherState, isLock, timeSec, masterAlpha)
                return
            }

            val isLongFormFocus = state.lyrics.isEmpty() &&
                state.durationMs >= 20L * 60L * 1000L &&
                (state.packageName == "com.google.android.youtube" || state.packageName == "com.android.chrome")

            if (state === activeState) {
                var targetPace = 1.0f
                var targetRelax = 0.0f
                if (state.lyrics.isNotEmpty() && state.isPlaying) {
                    val approxIdx = LrcParser.findLineIndex(state.lyrics, state.currentPositionMs())
                    if (approxIdx in 0 until state.lyrics.lastIndex) {
                        val lineGapMs = (state.lyrics[approxIdx + 1].timeMs - state.lyrics[approxIdx].timeMs).coerceAtLeast(500L)
                        targetPace = (3500f / lineGapMs.toFloat()).coerceIn(0.75f, 1.32f)
                        if (lineGapMs > 10_000L) targetRelax = 1.0f
                    }
                }
                lyricPaceScale += (targetPace - lyricPaceScale) * 0.04f
                gapRelaxFactor += (targetRelax - gapRelaxFactor) * 0.03f
            }

            val art = state.processedArt
            val accent: Int
            val primary: Int
            val secondary: Int
            val moodScale: Float
            val physicsRegime: Int

            if (state.isNotebookLm) {
                // Unified serene 360-deg full-screen color wheel (~80s/cycle: visibly glides across every color family like butter!)
                // Quantized to 2-deg steps for buttery transitions & high shader cache hits at 120 Hz
                val baseHue = ((state.title.hashCode() and 0x7FFFFFFF) % 360).toFloat()
                val rawHueA = (baseHue + (studioPhase * 4.5).toFloat()) % 360f
                val hueA = ((rawHueA / 2f).toInt() * 2f) % 360f
                val hueB = (hueA + 55f) % 360f
                val hueC = (hueA + 115f) % 360f
                nbHslBuf[0] = hueA; nbHslBuf[1] = 0.78f; nbHslBuf[2] = 0.48f
                primary = ColorUtils.HSLToColor(nbHslBuf)
                nbHslBuf[0] = hueB; nbHslBuf[1] = 0.84f; nbHslBuf[2] = 0.66f
                accent = ColorUtils.HSLToColor(nbHslBuf)
                nbHslBuf[0] = hueC; nbHslBuf[1] = 0.74f; nbHslBuf[2] = 0.36f
                secondary = ColorUtils.HSLToColor(nbHslBuf)
                moodScale = 0.92f
                physicsRegime = 1 // Aurora Silk Drift sweeping the entire screen smoothly (skips heavy static bitmap + scrim!)
            } else {
                if (art != null) {
                    val breathSec = if (isLongFormFocus) 22.0 else art.moodBreathPeriodSec
                    val breathAmp = if (isLongFormFocus) 0.009f else 0.0175f
                    drawBreathingBackdrop(canvas, art.blurredBackdrop, state.isPlaying && !isLowBattery, timeSec, masterAlpha, breathSec, breathAmp)
                    // BeatWall v25.2 — Velvet OLED Contrast Veil + Radial Cinema Vignette are pre-baked into art.blurredBackdrop (0 per-frame overdraw!)
                } else if (auraConfig.mode == WallpaperMode.AURA) {
                    // Keep the live Luminous Aura seamlessly visible while incoming cover art loads (zero dark-blue flash!)
                    auraEngine.draw(canvas, width, height, auraConfig, lockBlend, smoothZoom, masterAlpha)
                }
                accent = art?.lyricAccentColor ?: if (auraConfig.mode == WallpaperMode.AURA) auraEngine.currentAccentColor() else 0xFF7DD3FC.toInt()
                primary = art?.primaryGlowColor ?: if (auraConfig.mode == WallpaperMode.AURA) auraEngine.currentPrimaryColor() else 0xFF38BDF8.toInt()
                secondary = art?.secondaryGlowColor ?: if (auraConfig.mode == WallpaperMode.AURA) auraEngine.currentSecondaryColor() else 0xFF1E293B.toInt()
                moodScale = art?.moodGlowScale ?: 1.0f
                physicsRegime = if (isLongFormFocus) 0 else (art?.moodRegime ?: 2)
            }

            val homeAnimFade = if (state.isNotebookLm) (1f - lockBlend * 0.45f).coerceIn(0.55f, 1f) else (1f - lockBlend).coerceIn(0f, 1f)
            if (homeAnimFade > 0.02f && (state.isPlaying || proceduralAnimator.isCoasting() || state.isNotebookLm) && !isLowBattery) {
                val lyricCalm = if (state.showLyrics && state.lyrics.isNotEmpty()) 0.80f else 1.00f
                // End-of-Song Stage Lights: gently exhale aura in the final 7s of a track before the next song blooms
                val remMs = if (state.durationMs > 15_000L) (state.durationMs - state.currentPositionMs()) else 99_999L
                val stageFade = if (remMs in 0L..7000L) (0.62f + 0.38f * (remMs / 7000f)) else 1.0f
                // Chorus & Drop Glow: gently widens/brightens aura during loud choruses/drops and dims softly on quiet verses
                val chorusScale = (1f + ((beatReactor.chorusIntensity - 0.22f) * 0.55f + beatReactor.bass * 0.38f + beatReactor.beatHit * 0.22f) * beatReactor.liveMix) * stageFade
                val animScale = (moodScale * lyricCalm * homeAnimFade * (1f - 0.25f * gapRelaxFactor) * (if (isLongFormFocus) 0.50f else 1.0f) * chorusScale).coerceIn(0f, 1.32f)
                val animAlpha = (masterAlpha * animScale).toInt().coerceIn(0, 255)
                val liveBass = beatReactor.bass * beatReactor.liveMix
                val liveMid = beatReactor.mid * beatReactor.liveMix
                val liveHit = beatReactor.beatHit * beatReactor.liveMix
                proceduralAnimator.draw(
                    canvas = canvas,
                    width = width,
                    height = height,
                    accent = accent,
                    primary = primary,
                    secondary = secondary,
                    regime = physicsRegime,
                    masterAlpha = animAlpha,
                    bass = liveBass,
                    mid = liveMid,
                    beatHit = liveHit
                )
            }

            val lb = lockBlend
            val isCurrent = state === activeState
            val lyrAlpha = (masterAlpha * (if (isCurrent) lyricsAlpha else prevLyricsAlpha)).toInt().coerceIn(0, 255)
            val layouts = if (isCurrent) centeredLayouts else prevCenteredLayouts
            val centers = if (isCurrent) lyricYCenters else prevLyricYCenters
            val maxWidths = if (isCurrent) lyricMaxLineW else prevLyricMaxLineW
            val stepPx = if (isCurrent) avgLineStep else prevAvgLineStep
            val yScroll = if (isCurrent) springY else prevSpringY
            val lyricComp = if (isCurrent) currentLyricComposition else prevLyricComposition
            val refrainFlags = if (isCurrent) lyricIsRefrain else prevLyricIsRefrain

            val hasActiveLyrics = !state.isNotebookLm && lyrAlpha > 2 && layouts.isNotEmpty() && centers.isNotEmpty()

            // Living-Day Mood Blend using cachedHourOfDay (zero Calendar allocations per frame!)
            if (smartSenseEnabled && !state.isNotebookLm) {
                val hr = cachedHourOfDay
                val dayTint = when {
                    hr in 5..9 -> 0x16F59E0B
                    hr in 21..23 || hr in 0..4 -> 0x1A1E1B4B
                    else -> 0
                }
                if (dayTint != 0) canvas.drawColor(dayTint)
            }

            if (state.isNotebookLm) {
                val headerTop = height * (0.085f + (0.305f - 0.085f) * lb)
                val headerFactor = if (state.isPlaying) 1f else 0.50f
                val headerAlpha = (headerAlphaFactor * 255f * headerFactor).toInt().coerceIn(0, 255)
                if (headerAlpha > 2) {
                    drawUnifiedCompactHeader(canvas, state, art, headerTop, timeSec, accent, primary, headerAlpha)
                }
                drawNotebookTwoHostStudio(canvas, state, lb, primary, secondary, accent, masterAlpha)
                return
            }

            val genreMood = if (state === activeState) currentClassicalMood else ClassicalMoodDetector.detect(state.title, state.artist)
            val displayAccent = harmonizeGenreAccent(state, genreMood, accent)

            // Living Liquid-Light Mesh Atmosphere + Velvet Cinema Vignette + Weightless Light Motes
            val lyricsShowingNow = state.showLyrics && state.lyrics.isNotEmpty() && !state.isNotebookLm
            if (!isLowBattery) {
                drawLiquidLightMesh(canvas, timeSec, primary, secondary, displayAccent, masterAlpha, lyricsShowingNow)
            }
            if (art == null) drawCinemaVignette(canvas, masterAlpha)
            // Smart Late-Night Softening (11 PM – 5 AM): gently dim OLED glow by ~25% in dark rooms
            val isLateNight = cachedHourOfDay >= 23 || cachedHourOfDay < 5
            if (isLateNight) {
                val nightVeilA = (masterAlpha * 0.24f).toInt().coerceIn(0, 72)
                if (nightVeilA > 2) {
                    canvas.drawColor(Color.argb(nightVeilA, 3, 5, 12))
                }
            }
            if (!isLowBattery) {
                val moteAlpha = if (isLateNight) (masterAlpha * 0.72f).toInt() else masterAlpha
                drawWeightlessLightMotes(canvas, displayAccent, moteAlpha)
            }

            val rawLyricAlpha = if (!state.isNotebookLm && layouts.isNotEmpty() && centers.isNotEmpty()) {
                (if (isCurrent) lyricsAlpha else prevLyricsAlpha).coerceIn(0f, 1f)
            } else 0f
            // BeatWall v25.4 — Steady Lyric Stage: never yank lyrics off-screen or jump silk ribbons up during 4s gaps between verses!
            val lyricModeBlend = rawLyricAlpha

            val cx = width * 0.50f
            val baseRibbonCy = height * (0.54f + 0.04f * lb)
            val vibrant = boostLyricAccent(displayAccent)
            val brightTip = ColorUtils.blendARGB(vibrant, Color.WHITE, 0.52f)
            val wavePhysicsMode = detectWavePhysicsMode(state, genreMood)
            val loadingHold = if (state.isFetchingLyrics && state.lyrics.isEmpty()) 0f else 1f
            val noLyricAlpha = (masterAlpha * (1f - lyricModeBlend) * loadingHold).toInt().coerceIn(0, 255)

            // BeatWall v24.3 — Outro Settling (final 10% of tracks >= 45s gently dims ribbons & glow)
            val outroProg = if (state.durationMs >= 45_000L) state.progressFraction() else 0f
            val outroCalm = if (outroProg > 0.90f) {
                1f - ((outroProg - 0.90f) / 0.10f).coerceIn(0f, 1f) * 0.32f
            } else 1f

            // BeatWall v25.3 — Living Worlds + Audio-Reactive Lighting + Instrumental Solo Bloom
            val activeWorldAsset = selectBackdropAsset(state, genreMood)
            val isArchwayLyrics = (lyricComp == LyricComposition.GOLDEN_ARCHWAY_POETRY && lyricModeBlend > 0.04f)
            val soloBloom = if (isCurrent && rawLyricAlpha > 0.1f) (1f - vocalStageBlend).coerceIn(0f, 1f) else 0f
            if (!isLongFormFocus && (noLyricAlpha > 4 || lyricModeBlend > 0.04f)) {
                val beatLightLift = (1f + (calmBass * 0.14f + calmSwell * 0.08f)).coerceIn(0.95f, 1.18f)
                val noLyricB = (if (isLateNight) (noLyricAlpha * 0.74f) else (noLyricAlpha * 0.92f)) * beatLightLift
                val lyricOverlayB = if (lyricModeBlend > 0.04f) {
                    val baseMult = if (isArchwayLyrics) 0.34f else 0.22f
                    val mult = baseMult + soloBloom * 0.38f
                    masterAlpha * (if (isLateNight) mult * 0.78f else mult) * lyricModeBlend
                } else 0f
                val backdropAlpha = (maxOf(noLyricB, lyricOverlayB) * outroCalm).toInt().coerceIn(0, 242)
                if (backdropAlpha > 3) {
                    val overrideAsset = if (isArchwayLyrics && activeWorldAsset == null) {
                        "golden_grand_hall.webp"
                    } else null
                    drawGenreArtBackdrop(canvas, state, genreMood, timeSec, backdropAlpha, overrideAsset, vibrant)
                    // Audio-reactive warm/vibrant focal spotlight bloom over the active world
                    if (!isLowBattery && noLyricAlpha > 14) {
                        drawAudioReactiveWorldGlow(canvas, activeWorldAsset, vibrant, brightTip, (noLyricAlpha * outroCalm).toInt())
                    }
                }
            }

            // BeatWall v25.4 — Upper vertical aurora bars permanently removed for a clean, pure velvet sky

            // Always draw Top-Left Compact Header ON TOP of transparent art so title & cover art are 100% crisp!
            // v25.6: Extra One UI lock-screen clock breathing room (0.345f locked -> 0.085f unlocked)
            val headerTop = height * (0.085f + (0.345f - 0.085f) * lb)
            val headerFactor = if (state.isPlaying) 1f else 0.50f
            val headerAlpha = (headerAlphaFactor * 255f * headerFactor).toInt().coerceIn(0, 255)
            if (headerAlpha > 2) {
                drawUnifiedCompactHeader(canvas, state, art, headerTop, timeSec, displayAccent, primary, headerAlpha)
            }

            // BeatWall v25.4 — Open serene center stage strictly for true No-Lyrics tracks (never during lyric tracks or loading!)
            val isTrueNoLyricTrack = state.lyrics.isEmpty() && !state.isFetchingLyrics
            if (noLyricAlpha > 4 && !isLongFormFocus && isTrueNoLyricTrack) {
                val isIndian = genreMood.style == InstrumentalStyle.INDIAN_CLASSICAL
                if (isIndian) {
                    drawGlidingSwarasRow(canvas, cx, baseRibbonCy - width * 0.085f, vibrant, brightTip, timeSec, noLyricAlpha)
                }
                // v25.8: Gently fade editorial caption after 8s so the dark-OLED world breathes pure
                val trackPosMs = state.currentPositionMs()
                val captionTimeFade = if (trackPosMs > 8000L) {
                    (1f - ((trackPosMs - 8000L).toFloat() / 3000f)).coerceIn(0f, 1f)
                } else 1f
                val captionAlpha = (noLyricAlpha * (1f - lb) * outroCalm * captionTimeFade).toInt().coerceIn(0, 225)
                if (captionAlpha > 6) {
                    drawNoLyricEditorialCaption(canvas, cx, height * 0.345f, genreMood, activeWorldAsset, vibrant, brightTip, captionAlpha)
                }
                if (!isLowBattery) {
                    drawWorldMicroAtmosphere(canvas, activeWorldAsset, vibrant, brightTip, timeSec, (noLyricAlpha * outroCalm).toInt())
                }
            }

            // BeatWall v26.9 — 8-World Generative Non-Lyrics Audio-Art Showcase + Acoustic Silk Ribbons
            val refrainLift = (1f + 0.24f * refrainBloomSmooth) * outroCalm
            val isSacredStage = (genreMood.style == InstrumentalStyle.SANSKRIT_DEVOTIONAL)
            val activeNonLyricStage = nonLyricStageEngine.resolveStageForTrack(
                state.trackKey,
                auraConfig.nonLyricStageStyle,
                isSacredStage
            )
            var drewCustomStage = false
            if (noLyricAlpha > 4 && !isLongFormFocus && !isLowBattery) {
                val liveBass = beatReactor.bass * beatReactor.liveMix
                val liveMid = beatReactor.mid * beatReactor.liveMix
                val liveTreble = beatReactor.treble * beatReactor.liveMix
                val liveHit = beatReactor.beatHit * beatReactor.liveMix
                drewCustomStage = nonLyricStageEngine.drawStage(
                    canvas = canvas,
                    width = width,
                    height = height,
                    centerY = baseRibbonCy,
                    style = activeNonLyricStage,
                    primary = primary,
                    vibrant = vibrant,
                    brightTip = brightTip,
                    timeSec = timeSec,
                    bass = liveBass,
                    mid = liveMid,
                    treble = liveTreble,
                    beatHit = liveHit,
                    masterAlpha = (noLyricAlpha * outroCalm).toInt().coerceIn(0, 255),
                    density = density
                )
            }
            val backdropRibbonAlpha = (masterAlpha * 0.17f * refrainLift * maxOf(lyricModeBlend, 1f - loadingHold)).toInt().coerceIn(0, 255)
            val silkAlpha = if (drewCustomStage) {
                maxOf((noLyricAlpha * 0.20f).toInt(), backdropRibbonAlpha)
            } else {
                maxOf(noLyricAlpha, backdropRibbonAlpha)
            }
            if (silkAlpha > 2) {
                val sunkRibbonCy = baseRibbonCy + (height * 0.78f - baseRibbonCy) * (if (drewCustomStage) 1f else lyricModeBlend)
                drawSereneSilkRibbons(canvas, cx, sunkRibbonCy, vibrant, brightTip, timeSec, silkAlpha, wavePhysicsMode)
            }

            // BeatWall v25.1 — Luminous Golden Musical Notes & Stardust rising strictly below active lyrics (85.5% -> 69.5% Y)
            // Blooms higher & brighter during No-Lyrics/interludes!
            if (!isLowBattery && !isLongFormFocus && silkAlpha > 4) {
                val noteOriginY = baseRibbonCy + (height * 0.855f - baseRibbonCy) * lyricModeBlend
                val isMonolithCalm = (lyricComp == LyricComposition.MONOLITH_FOCUS && lyricModeBlend > 0.3f)
                val noteMasterAlpha = (masterAlpha * outroCalm * (if (isLateNight) 0.80f else 1f) * (if (isMonolithCalm) 0.52f else 1f)).toInt().coerceIn(0, 255)
                if (noteMasterAlpha > 4) {
                    drawRisingGoldenNotes(
                        canvas = canvas,
                        originY = noteOriginY,
                        vibrant = vibrant,
                        brightTip = brightTip,
                        timeSec = timeSec,
                        lyricBlend = lyricModeBlend,
                        isIndianStyle = (genreMood.style == InstrumentalStyle.INDIAN_CLASSICAL),
                        refrainLift = refrainLift,
                        masterAlpha = noteMasterAlpha
                    )
                }
            }

            // BeatWall v24.1 — Composition-Matched Subtle Backdrop Layer behind Lyrics:
            // Raga-Swara Flow -> whisper-faint gliding Indian swaras (no Western staff)
            // Monolith Focus  -> pure OLED black restraint (no staff clutter)
            // Musical Staff Poetry -> elevated 5-hairline silk staff with 3 pitch light-beads
            val isStaffPoetry = (lyricComp == LyricComposition.MUSICAL_STAFF_POETRY)
            val isRagaSwara = (lyricComp == LyricComposition.RAGA_SWARA_FLOW)
            val isMonolith = (lyricComp == LyricComposition.MONOLITH_FOCUS)
            if (isRagaSwara && !isLowBattery && lyricModeBlend > 0.04f) {
                val swaraAlpha = (masterAlpha * 0.28f * lyricModeBlend).toInt().coerceIn(0, 78)
                if (swaraAlpha > 3) {
                    val swaraY = height * (0.66f + (0.68f - 0.66f) * lb)
                    val ragaBronze = ColorUtils.blendARGB(vibrant, 0xFFD97706.toInt(), 0.45f)
                    val ragaTip = ColorUtils.blendARGB(brightTip, 0xFFFFEDD5.toInt(), 0.50f)
                    drawGlidingSwarasRow(canvas, cx, swaraY, ragaBronze, ragaTip, timeSec, (swaraAlpha * outroCalm).toInt())
                }
            } else if (isStaffPoetry && !isLowBattery) {
                val staffAlphaCap = if (isStaffPoetry) 74 else 42
                val staffAlphaFactor = if (isStaffPoetry) 0.25f else 0.14f
                val staffAlpha = (masterAlpha * staffAlphaFactor * lyricModeBlend).toInt().coerceIn(0, staffAlphaCap)
                if (staffAlpha > 2) {
                    val staffCy = height * (0.555f + (0.61f - 0.555f) * lb)
                    drawWhisperSilkStaff(canvas, cx, staffCy, vibrant, brightTip, timeSec, staffAlpha, showLightBeads = isStaffPoetry)
                }
            }

            if (lyricModeBlend > 0.01f) {
                // v25.6: One UI Lock-Screen Clock Breathing Room — clears Samsung lock clock while staying above fingerprint
                val clipTop = height * (0.205f + (0.455f - 0.205f) * lb)
                val clipBottom = height * (0.825f + (0.758f - 0.825f) * lb)
                val tiltFactor = if (smartSenseEnabled && !isLock && !isLowBattery && !deviceSense.isZenDnd) (1f - lb) else 0f
                val tiltPxX = smoothTiltX * density * 3.0f * tiltFactor
                val tiltPxY = smoothTiltY * density * 2.2f * tiltFactor
                val negSpaceTarget = if (auraConfig.smartNegativeSpaceLyrics && auraConfig.mode == WallpaperMode.AURA) {
                    auraEngine.currentNegativeSpaceY.coerceIn(0.32f, 0.64f)
                } else 0.512f
                val homeAnchor = 0.512f + (negSpaceTarget - 0.512f) * 0.45f
                val centerY = height * (homeAnchor + (0.595f - homeAnchor) * lb) + tiltPxY
                val centerX = width * 0.06f + tiltPxX

                drawWindowedKaraokeLyrics(
                    canvas = canvas,
                    state = state,
                    layouts = layouts,
                    yCenters = centers,
                    maxLineWidths = maxWidths,
                    lineStepPx = stepPx,
                    scrollY = yScroll,
                    centerX = centerX,
                    centerY = centerY,
                    clipTop = clipTop,
                    clipBottom = clipBottom,
                    accentColor = displayAccent,
                    masterAlpha = (lyrAlpha * (if (isCurrent) vocalStageBlend else 1f)).toInt().coerceIn(0, 255),
                    frameTimeNanos = frameTimeNanos,
                    composition = lyricComp,
                    refrainFlags = refrainFlags,
                    isCurrentTrack = isCurrent
                )
            }
        }

        private fun projectAzimuthToX(azDeg: Float): Float {
            // Panoramic East (60°) -> South (180°) -> West (300°) sky window centered on South (180°)
            // Signed offset prevents NE rises (<60°) from wrapping around to the West/right edge.
            var signedFromSouth = ((azDeg - 180f) % 360f + 540f) % 360f - 180f
            val frac = ((signedFromSouth + 120f) / 240f).coerceIn(0.06f, 0.94f)
            return width * (0.08f + 0.84f * frac)
        }

        private fun projectAltitudeToY(altDeg: Float, horizonY: Float, lockBlendVal: Float): Float {
            val topY = height * (0.07f + 0.02f * lockBlendVal)
            val altFrac = (altDeg / 85f).coerceIn(-0.08f, 1.0f)
            return horizonY - (horizonY - topY) * altFrac
        }

        private fun drawMotherEarthCircadianScene(
            canvas: Canvas,
            circ: CircadianTheme,
            sky: SkySnapshot,
            weatherState: WeatherState,
            isLock: Boolean,
            timeSec: Double,
            masterAlpha: Int
        ) {
            val isDay = sky.sunAltDeg > -2f
            val horizonY = landscapeEngine.horizonY(height, lockBlend)
            val weather = weatherState.sky
            val clarityBoost = landscapeEngine.skyClarityBoost(cachedDayOfYear)
            val rawWindDir = -sin(Math.toRadians(weatherState.windDirDeg.toDouble())).toFloat()
            val windDir = if (abs(rawWindDir) < 0.25f) (if (rawWindDir >= 0f) 0.25f else -0.25f) else rawWindDir

            val sunX = projectAzimuthToX(sky.sunAzDeg)
            val sunY = projectAltitudeToY(sky.sunAltDeg, horizonY, lockBlend)
            val moonX = projectAzimuthToX(sky.moonAzDeg)
            val moonY = projectAltitudeToY(sky.moonAltDeg, horizonY, lockBlend)
            val orbX = if (sky.sunAltDeg > -0.5f) sunX else moonX

            fun drawSoftOval(cx: Float, cy: Float, rx: Float, ry: Float, colWithAlpha: Int) {
                if (rx <= 0.5f || ry <= 0.5f) return
                val sh = getCachedSoftRadialShader(colWithAlpha)
                orbPaint.shader = sh
                canvas.save()
                try {
                    canvas.translate(cx, cy)
                    canvas.scale(rx, ry)
                    canvas.drawCircle(0f, 0f, 1f, orbPaint)
                } finally {
                    orbPaint.shader = null
                    canvas.restore()
                }
            }

            // Clip all sky bodies strictly above the sea horizon
            canvas.save()
            canvas.clipRect(0f, 0f, width.toFloat(), horizonY)

            // 1A. Milky Way Band (rotates with LST during dark astronomical night)
            val mwFade = ((-10f - sky.sunAltDeg) / 8f).coerceIn(0f, 1f)
            if (mwFade > 0.05f && visibleMwCount > 0 && weather == SkyWeather.CLEAR) {
                val mwCol = (0x00A5B4FC) or (((masterAlpha * 0.09f * mwFade * clarityBoost).toInt().coerceIn(0, 255)) shl 24)
                for (mIdx in 0 until visibleMwCount) {
                    drawSoftOval(mwX[mIdx], mwY[mIdx], width * 0.24f, height * 0.09f, mwCol)
                }
            }

            // 1B. Real Sidereal Stars & 5 Naked-Eye Planets (magnitude-thresholded at twilight)
            val starFade = ((-3f - sky.sunAltDeg) / 9f).coerceIn(0f, 1f)
            if (starFade > 0.02f) {
                val cloudDim = (1f - (weatherState.cloudCoverPct / 140f)).coerceIn(0.25f, 1f)
                orbPaint.shader = null
                for (i in 0 until visibleStarCount) {
                    // Brightest stars emerge earlier in twilight
                    val magThresh = ((-3f - sky.sunAltDeg) / 9f) * 4.5f - 1.5f
                    if (starMag[i] > magThresh) continue
                    val twinkle = 0.45f + 0.55f * ((sin(timeSec * 1.3 + i * 1.7) + 1.0) * 0.5).toFloat()
                    orbPaint.color = starCol[i]
                    orbPaint.alpha = (masterAlpha * 0.62f * starFade * cloudDim * twinkle).toInt().coerceIn(0, 255)
                    canvas.drawCircle(starX[i], starY[i], starR[i] * (density * 0.42f), orbPaint)
                }

                // 5 Naked-Eye Planets (Mercury, Venus, Mars, Jupiter, Saturn)
                for (p in sky.planets) {
                    val px = projectAzimuthToX(p.azDeg)
                    val py = projectAltitudeToY(p.altDeg, horizonY, lockBlend)
                    orbPaint.color = p.color
                    orbPaint.alpha = (masterAlpha * 0.90f * starFade * cloudDim).toInt().coerceIn(0, 255)
                    canvas.drawCircle(px, py, density * (if (p.name == "Venus" || p.name == "Jupiter") 2.1f else 1.5f), orbPaint)
                }

                // 1C. Cycle-Hashed Varied Shooting Stars (+ Meteor Shower Peak Boost)
                if (starFade > 0.45f && weather == SkyWeather.CLEAR) {
                    val period = if (sky.isMeteorShowerPeak || circ.particleKind == 4) 10.0 else 26.0
                    val cycle = kotlin.math.floor(timeSec / period).toLong()
                    val phase = timeSec % period
                    val dur = 0.65 + ((cycle * 37L) % 3) * 0.12
                    if (phase < dur) {
                        val h1 = abs(sin(cycle * 12.9898)).toFloat()
                        val h2 = abs(sin(cycle * 78.233)).toFloat()
                        val dir = if (cycle % 2L == 0L) 1f else -1f
                        val startX = width * (0.18f + 0.64f * h1)
                        val startY = height * (0.07f + 0.24f * h2)
                        val prog = (phase / dur).toFloat()
                        val dxSpan = width * (0.24f + 0.14f * h2) * dir
                        val dySpan = height * (0.10f + 0.08f * h1)
                        val sx = startX + dxSpan * prog
                        val sy = startY + dySpan * prog
                        val tail = 0.18f * (1f - prog * 0.4f)
                        val ex = sx - dxSpan * tail
                        val ey = sy - dySpan * tail
                        val fade = sin(prog * PI).toFloat() * starFade
                        baselinePaint.strokeWidth = density * 1.35f
                        baselinePaint.color = Color.WHITE
                        baselinePaint.alpha = (masterAlpha * 0.80f * fade).toInt().coerceIn(0, 255)
                        canvas.drawLine(sx, sy, ex, ey, baselinePaint)
                    }
                }
            }

            // 2A. Real Sun (or Solar Eclipse Corona!) with Kasten-Young Air-Mass Color
            if (sky.sunAltDeg > -3f) {
                val horizonFade = ((sky.sunAltDeg + 3f) / 3f).coerceIn(0f, 1f)
                val coronaCol = if (isCharging) 0xFF34D399.toInt() else sky.sunCoronaColor
                val pulse = if (isCharging) 0.75f + 0.25f * sin(timeSec * 2.2).toFloat() else 1f
                val glowR = width * 0.16f
                val sunGlowAlpha = (masterAlpha * 0.48f * horizonFade * pulse).toInt().coerceIn(0, 255)
                drawSoftOval(sunX, sunY, glowR, glowR, (coronaCol and 0x00FFFFFF) or (sunGlowAlpha shl 24))

                orbPaint.color = if (sky.isSolarEclipse) 0xFF05060A.toInt() else sky.sunColor
                orbPaint.alpha = (masterAlpha * 0.94f * horizonFade).toInt()
                canvas.drawCircle(sunX, sunY, width * 0.021f, orbPaint)
            }

            // 2B. Real-Phase Moon with Air-Mass Orange->Silver Color, Bright-Limb Tilt & Daytime Blending
            if (sky.moonAltDeg > -2f) {
                val moonHorizonFade = ((sky.moonAltDeg + 2f) / 2.5f).coerceIn(0f, 1f)
                val dayVisibility = if (isDay) 0.38f else 0.94f
                val r = width * 0.024f * sky.moonSizeScale
                val moonGlowR = r * 5.2f
                val glowCol = if (isCharging && sky.sunAltDeg <= -3f) 0xFF34D399.toInt() else sky.moonCoronaColor
                val moonGlowAlpha = (masterAlpha * 0.36f * moonHorizonFade * dayVisibility).toInt().coerceIn(0, 255)
                drawSoftOval(moonX, moonY, moonGlowR, moonGlowR, (glowCol and 0x00FFFFFF) or (moonGlowAlpha shl 24))

                canvas.save()
                canvas.translate(moonX, moonY)
                canvas.rotate(-sky.moonLimbTiltDeg - 90f)

                if (!isDay) {
                    orbPaint.color = sky.moonColor
                    orbPaint.alpha = (masterAlpha * 0.12f * moonHorizonFade).toInt()
                    canvas.drawCircle(0f, 0f, r, orbPaint)
                }

                val k = sky.moonIllumination.coerceIn(0.02f, 1f)
                val termRx = r * kotlin.math.abs(2f * k - 1f)
                moonPath.reset()
                arcRect.set(-r, -r, r, r)
                moonPath.arcTo(arcRect, -90f, 180f, true)
                arcRect.set(-termRx, -r, termRx, r)
                if (k >= 0.5f) {
                    moonPath.arcTo(arcRect, 90f, 180f, false)
                } else {
                    moonPath.arcTo(arcRect, 90f, -180f, false)
                }
                moonPath.close()

                orbPaint.color = sky.moonColor
                orbPaint.alpha = (masterAlpha * dayVisibility * moonHorizonFade).toInt()
                canvas.drawPath(moonPath, orbPaint)
                canvas.restore()
            }

            // 3. Flagship Daytime Sky Elegance (zero-allocation, 120 Hz):
            //    22° solar halo, high cirrus wisps, sculpted sunlit cumulus banks, diagonal god-rays,
            //    rare high-altitude contrails, aerial-perspective horizon mist & biome-aware air glints.
            val dayFactor = ((sky.sunAltDeg + 2f) / 6f).coerceIn(0f, 1f)
            if (dayFactor > 0.01f) {
                val windFactor = (0.75f + weatherState.windKmh / 24f).coerceIn(0.65f, 1.85f)
                val lowMix = (weatherState.cloudLowPct / 100f).coerceIn(0f, 1f)
                val highMix = (weatherState.cloudHighPct / 100f).coerceIn(0f, 1f)
                val isStormy = weather == SkyWeather.RAIN || weather == SkyWeather.THUNDERSTORM
                val cloudScale = (0.52f + (weatherState.cloudCoverPct / 100f) * 0.85f).coerceIn(0.50f, 1.38f)
                val sunRimRgb = sky.sunColor and 0x00FFFFFF

                // 3A. Soft atmospheric solar bloom (replaces hard wireframe ring with natural sky scatter)
                if (!isStormy && sky.sunAltDeg > 5f) {
                    val haloVis = ((sky.sunAltDeg - 5f) / 14f).coerceIn(0f, 1f)
                    val bloomRgb = ColorUtils.blendARGB(sky.sunColor, Color.WHITE, 0.45f) and 0x00FFFFFF
                    val outerA = (masterAlpha * 0.095f * haloVis * dayFactor).toInt().coerceIn(0, 255)
                    val innerA = (masterAlpha * 0.14f * haloVis * dayFactor).toInt().coerceIn(0, 255)
                    drawSoftOval(sunX, sunY, width * 0.34f, width * 0.34f, bloomRgb or (outerA shl 24))
                    drawSoftOval(sunX, sunY, width * 0.16f, width * 0.16f, bloomRgb or (innerA shl 24))
                }

                // 3B. Rare high-altitude airplane contrail: covers the FULL path from entry edge -> jet tip,
                //     then lingers across the entire sky while gently drifting & dissolving in the wind!
                if (!isStormy && sky.sunAltDeg > 8f) {
                    val cPeriod = 125.0
                    val cCycle = kotlin.math.floor(timeSec / cPeriod).toLong()
                    val cPhase = timeSec % cPeriod
                    val flyDur = 24.0
                    val lingerDur = 20.0
                    if (cPhase < flyDur + lingerDur) {
                        val ch1 = abs(sin(cCycle * 17.31 + 1.1)).toFloat()
                        val ch2 = abs(sin(cCycle * 43.17 + 2.3)).toFloat()
                        val cDir = if (cCycle % 2L == 0L) 1f else -1f
                        val flyProg = (cPhase / flyDur).toFloat().coerceIn(0f, 1f)
                        val lingerProg = ((cPhase - flyDur) / lingerDur).toFloat().coerceIn(0f, 1f)
                        val windDriftY = lingerProg * height * 0.012f
                        val sx0 = if (cDir > 0f) -width * 0.04f else width * 1.04f
                        val sy0 = height * (0.10f + 0.13f * ch1) + windDriftY
                        val spanX = width * 1.08f * cDir
                        val spanY = height * (0.04f + 0.05f * ch2) * (if (cCycle % 3L == 0L) -1f else 1f)
                        val tipX = sx0 + spanX * flyProg
                        val tipY = sy0 + spanY * flyProg
                        val dissolve = (1f - lingerProg * lingerProg).coerceIn(0f, 1f) * dayFactor

                        // Full-path soft outer plume (entry edge -> current jet position, puffs slightly as it lingers)
                        baselinePaint.color = Color.WHITE
                        baselinePaint.strokeWidth = density * (2.2f + lingerProg * 3.0f)
                        baselinePaint.alpha = (masterAlpha * 0.10f * dissolve).toInt().coerceIn(0, 255)
                        canvas.drawLine(sx0, sy0, tipX, tipY, baselinePaint)

                        // Full-path crisp inner vapor trail (fades smoothly during linger)
                        baselinePaint.strokeWidth = density * (0.95f + lingerProg * 0.7f)
                        baselinePaint.alpha = (masterAlpha * 0.24f * dissolve * (1f - lingerProg * 0.45f)).toInt().coerceIn(0, 255)
                        canvas.drawLine(sx0, sy0, tipX, tipY, baselinePaint)

                        // Brighter freshly-condensed core just behind the jet while flying
                        if (cPhase < flyDur) {
                            val freshStart = (flyProg - 0.18f).coerceAtLeast(0f)
                            val fx = sx0 + spanX * freshStart
                            val fy = sy0 + spanY * freshStart
                            baselinePaint.strokeWidth = density * 1.15f
                            baselinePaint.alpha = (masterAlpha * 0.34f * dayFactor).toInt().coerceIn(0, 255)
                            canvas.drawLine(fx, fy, tipX, tipY, baselinePaint)

                            orbPaint.shader = null
                            orbPaint.color = Color.WHITE
                            orbPaint.alpha = (masterAlpha * 0.80f * dayFactor).toInt().coerceIn(0, 255)
                            canvas.drawCircle(tipX, tipY, density * 1.30f, orbPaint)
                        }
                    }
                }

                // 3C. Layer 1: Feathered wind-swept high-altitude cirrus streaks (zero hard noodle edges)
                val cirrusRgb = ColorUtils.blendARGB(Color.WHITE, circ.horizonColor, 0.22f) and 0x00FFFFFF
                val cirrusBoost = 0.72f + 0.50f * highMix
                for (wIdx in 0 until 3) {
                    val wSpeed = (0.0012f + wIdx * 0.00035f) * windFactor * windDir
                    val wx = ((((0.14 + wIdx * 0.34 + timeSec * wSpeed) % 1.56 + 1.56) % 1.56 - 0.28).toFloat()) * width
                    val wy = height * (0.145f + wIdx * 0.052f)
                    val rx = width * (0.24f + (wIdx % 2) * 0.07f)
                    val ry = height * (0.0065f + (wIdx % 2) * 0.0020f)
                    val cA = (masterAlpha * 0.14f * cirrusBoost * dayFactor).toInt().coerceIn(0, 255)
                    val cA2 = (masterAlpha * 0.09f * cirrusBoost * dayFactor).toInt().coerceIn(0, 255)
                    drawSoftOval(wx, wy, rx, ry, cirrusRgb or (cA shl 24))
                    drawSoftOval(wx + width * 0.09f * windDir, wy - height * 0.005f, rx * 0.68f, ry * 0.72f, cirrusRgb or (cA2 shl 24))
                }

                // 3D. Layer 2: Naturalistic Volumetric Cumulus Clouds (overhead -> mid-sky -> distant horizon perspective)
                //     Built from overlapping soft radial cotton puffs with real underside self-shadowing & sunlit crowns (0 allocs/frame)
                val cloudCrownRgb = (if (isStormy) {
                    ColorUtils.blendARGB(0xFFA8B5C4.toInt(), circ.horizonColor, 0.25f)
                } else {
                    ColorUtils.blendARGB(Color.WHITE, sky.sunColor, 0.12f)
                }) and 0x00FFFFFF
                val cloudBodyRgb = (if (isStormy) {
                    ColorUtils.blendARGB(0xFF7B8CA0.toInt(), circ.horizonColor, 0.20f)
                } else {
                    ColorUtils.blendARGB(Color.WHITE, circ.horizonColor, 0.14f)
                }) and 0x00FFFFFF
                val cloudShadeRgb = (if (isStormy) {
                    ColorUtils.blendARGB(0xFF283548.toInt(), circ.primary, 0.35f)
                } else {
                    ColorUtils.blendARGB(circ.primary, 0xFF94A8C0.toInt(), 0.58f)
                }) and 0x00FFFFFF

                fun drawVolumetricCumulus(cx: Float, cy: Float, wSpan: Float, hSpan: Float, alphaScale: Float, seedIdx: Int) {
                    val sunSide = if (sunX >= cx) 1f else -1f
                    val flip = if (seedIdx % 2 == 0) 1f else -1f
                    val shadeA = (masterAlpha * alphaScale * 0.42f).toInt().coerceIn(0, 255)
                    val bodyA = (masterAlpha * alphaScale * 0.62f).toInt().coerceIn(0, 255)
                    val crownA = (masterAlpha * alphaScale * 0.74f).toInt().coerceIn(0, 255)
                    val rimA = (masterAlpha * alphaScale * 0.24f).toInt().coerceIn(0, 255)

                    // 1. Soft cool underside shadow puffs (gives real 3D cotton weight & flat cumulus base)
                    drawSoftOval(cx - wSpan * 0.24f * flip, cy + hSpan * 0.22f, wSpan * 0.52f, hSpan * 0.34f, cloudShadeRgb or (shadeA shl 24))
                    drawSoftOval(cx + wSpan * 0.26f * flip, cy + hSpan * 0.20f, wSpan * 0.48f, hSpan * 0.32f, cloudShadeRgb or (shadeA shl 24))

                    // 2. Overlapping billowy body puffs (organic cauliflower cluster, zero razor edges)
                    drawSoftOval(cx - wSpan * 0.54f * flip, cy + hSpan * 0.06f, wSpan * 0.38f, hSpan * 0.42f, cloudBodyRgb or (bodyA shl 24))
                    drawSoftOval(cx - wSpan * 0.18f * flip, cy - hSpan * 0.16f, wSpan * 0.48f, hSpan * 0.56f, cloudBodyRgb or (bodyA shl 24))
                    drawSoftOval(cx + wSpan * 0.24f * flip, cy - hSpan * 0.22f, wSpan * 0.50f, hSpan * 0.62f, cloudBodyRgb or (bodyA shl 24))
                    drawSoftOval(cx + wSpan * 0.58f * flip, cy + hSpan * 0.04f, wSpan * 0.36f, hSpan * 0.40f, cloudBodyRgb or (bodyA shl 24))

                    // 3. Bright sunlit snowy-white top crowns shifted slightly toward the real Sun
                    drawSoftOval(cx + wSpan * (0.20f * flip + 0.08f * sunSide), cy - hSpan * 0.34f, wSpan * 0.40f, hSpan * 0.46f, cloudCrownRgb or (crownA shl 24))
                    drawSoftOval(cx - wSpan * (0.16f * flip - 0.08f * sunSide), cy - hSpan * 0.24f, wSpan * 0.36f, hSpan * 0.42f, cloudCrownRgb or (crownA shl 24))
                    if (!isStormy) {
                        drawSoftOval(cx + sunSide * wSpan * 0.28f, cy - hSpan * 0.28f, wSpan * 0.42f, hSpan * 0.42f, sunRimRgb or (rimA shl 24))
                    }
                }

                var nearSunBeam = 0f
                val cumulusBoost = (0.58f + (weatherState.cloudCoverPct / 100f) * 0.72f).coerceIn(0.55f, 1.32f)

                // Distant horizon perspective cloudlets (4 tiny soft tufts receding into horizon mist)
                for (dIdx in 0 until 4) {
                    val dSpeed = (0.0011f + dIdx * 0.00022f) * windFactor * windDir
                    val dcx = ((((0.08 + dIdx * 0.28 + timeSec * dSpeed) % 1.32 + 1.32) % 1.32 - 0.16).toFloat()) * width
                    val dcy = height * (0.495f + (dIdx % 2) * 0.032f)
                    drawVolumetricCumulus(dcx, dcy, width * (0.095f + (dIdx % 2) * 0.025f), height * 0.014f, 0.24f * cumulusBoost * dayFactor, dIdx + 10)
                }

                // Mid-sky natural cumulus clouds (3 medium fluffy cotton clouds)
                for (mIdx in 0 until 3) {
                    val mSpeed = (0.0020f + mIdx * 0.00045f) * windFactor * windDir
                    val mcx = ((((0.15 + mIdx * 0.36 + timeSec * mSpeed) % 1.48 + 1.48) % 1.48 - 0.24).toFloat()) * width
                    val mcy = height * (0.315f + mIdx * 0.056f)
                    val mw = width * (0.16f + (mIdx % 2) * 0.045f) * (0.88f + 0.24f * lowMix)
                    val mh = height * (0.024f + (mIdx % 2) * 0.006f) * (0.86f + 0.28f * lowMix)
                    drawVolumetricCumulus(mcx, mcy, mw, mh, 0.36f * cumulusBoost * dayFactor, mIdx + 3)
                    val dSun = kotlin.math.abs(mcx - sunX) / (mw * 1.4f)
                    if (dSun < 1f) nearSunBeam = maxOf(nearSunBeam, 1f - dSun)
                }

                // Overhead foreground cumulus (2 larger, stately sunlit cotton clouds near the top)
                for (hIdx in 0 until 2) {
                    val hSpeed = (0.0028f + hIdx * 0.0006f) * windFactor * windDir
                    val hcx = ((((0.22 + hIdx * 0.56 + timeSec * hSpeed) % 1.60 + 1.60) % 1.60 - 0.30).toFloat()) * width
                    val hcy = height * (0.195f + hIdx * 0.055f)
                    val hw = width * (0.24f + hIdx * 0.05f) * (0.90f + 0.22f * lowMix)
                    val hh = height * (0.036f + hIdx * 0.006f) * (0.88f + 0.25f * lowMix)
                    drawVolumetricCumulus(hcx, hcy, hw, hh, 0.44f * cumulusBoost * dayFactor, hIdx)
                    val dSun = kotlin.math.abs(hcx - sunX) / (hw * 1.3f)
                    if (dSun < 1f) nearSunBeam = maxOf(nearSunBeam, 1f - dSun)
                }

                // 3E. Soft dispersed atmospheric sunlight scatter toward the lower horizon (zero hard straight edges!)
                val rayStrength = maxOf(nearSunBeam, if (!isStormy && sky.sunAltDeg in 6f..38f) 0.35f else 0f)
                if (!isStormy && rayStrength > 0.05f && sky.sunAltDeg > 4f) {
                    val spanY = (horizonY - sunY).coerceAtLeast(height * 0.12f)
                    val driftX = (sunX - width * 0.5f) * 0.08f
                    val midA = (masterAlpha * 0.055f * rayStrength * dayFactor).toInt().coerceIn(0, 255)
                    val lowA = (masterAlpha * 0.048f * rayStrength * dayFactor).toInt().coerceIn(0, 255)
                    drawSoftOval(sunX + driftX * 0.5f, sunY + spanY * 0.58f, width * 0.26f, spanY * 0.38f, sunRimRgb or (midA shl 24))
                    drawSoftOval(sunX + driftX, horizonY - spanY * 0.16f, width * 0.38f, spanY * 0.32f, sunRimRgb or (lowA shl 24))
                }

                // 3F. Aerial-perspective warm-pearl horizon mist (Firewatch atmospheric depth across all 20 worlds)
                val aerialMistRgb = ColorUtils.blendARGB(circ.horizonColor, Color.WHITE, 0.32f) and 0x00FFFFFF
                val aerialAlpha = (masterAlpha * (if (isStormy) 0.12f else 0.18f) * dayFactor).toInt().coerceIn(0, 255)
                drawSoftOval(width * 0.5f, horizonY - height * 0.008f, width * 0.88f, height * 0.055f, aerialMistRgb or (aerialAlpha shl 24))

                // 3G. Biome-aware sunlit afternoon air glints (skipped on Volcanic Caldera & Aurora Fjord)
                if (!isStormy && sky.sunAltDeg > 6f) {
                    val curBiome = landscapeEngine.biomeForDay(cachedDayOfYear)
                    if (curBiome != WorldBiome.VOLCANIC_CALDERA && curBiome != WorldBiome.AURORA_FJORD) {
                        val isCoastalWorld = curBiome == WorldBiome.COASTAL_OCEAN ||
                            curBiome == WorldBiome.COASTAL_REEDS ||
                            curBiome == WorldBiome.CRYSTAL_COVE ||
                            curBiome == WorldBiome.LIGHTHOUSE_CLIFF ||
                            curBiome == WorldBiome.SANTORINI_CLIFFSIDE
                        val glintCol = if (isCoastalWorld) 0xFFE0F2FE.toInt() else ColorUtils.blendARGB(sky.sunColor, Color.WHITE, 0.55f)
                        val glintDayVis = ((sky.sunAltDeg - 6f) / 10f).coerceIn(0f, 1f)
                        orbPaint.shader = null
                        orbPaint.color = glintCol
                        for (g in 0 until 10) {
                            val gSpeed = (0.008 + (g % 4) * 0.0025) * windFactor * windDir
                            val gx = ((((g * 0.113 + timeSec * gSpeed) % 1.0) + 1.0) % 1.0).toFloat() * width
                            val gy = height * (0.28f + (g % 5) * 0.068f) + sin(timeSec * (0.65 + g * 0.12) + g * 1.9).toFloat() * density * 7f
                            val twinkle = 0.35f + 0.65f * ((sin(timeSec * (1.2 + g * 0.25) + g * 2.1) + 1.0) * 0.5).toFloat()
                            orbPaint.alpha = (masterAlpha * 0.145f * glintDayVis * twinkle).toInt().coerceIn(0, 255)
                            canvas.drawCircle(gx, gy, density * (0.95f + (g % 3) * 0.35f), orbPaint)
                        }
                    }
                }
            }

            // 3B. Golden-Hour Horizon Scatter & Weather Rain / Lightning (scaled by precipitation & visibility)
            if (sky.sunAltDeg in -6f..8f) {
                val ghStrength = (1f - kotlin.math.abs(sky.sunAltDeg - 1f) / 7f).coerceIn(0f, 1f)
                val ghAlpha = (masterAlpha * 0.28f * ghStrength).toInt().coerceIn(0, 255)
                val ghRgb = sky.sunCoronaColor and 0x00FFFFFF
                drawSoftOval(sunX, horizonY, width * 0.72f, height * 0.085f, ghRgb or (ghAlpha shl 24))
            }

            val visFog = ((4500f - weatherState.visibilityM) / 4000f).coerceIn(0f, 1f)
            if (weather == SkyWeather.CLOUDY || weather == SkyWeather.RAIN || weather == SkyWeather.THUNDERSTORM || visFog > 0.1f) {
                val baseHaze = if (weather == SkyWeather.CLOUDY) 0.16f else if (weather == SkyWeather.CLEAR) 0.08f else 0.12f
                val hazeAlpha = (masterAlpha * (baseHaze + visFog * 0.16f)).toInt().coerceIn(0, 255)
                drawSoftOval(width * 0.5f, horizonY - height * 0.04f, width * 0.85f, height * 0.09f, (0x00CBD5E1) or (hazeAlpha shl 24))
            }

            if (weather == SkyWeather.THUNDERSTORM) {
                val flashPhase = timeSec % 18.0
                if (flashPhase < 0.25) {
                    val fEnv = sin((flashPhase / 0.25) * PI).toFloat()
                    val fAlpha = (masterAlpha * 0.36f * fEnv).toInt().coerceIn(0, 255)
                    drawSoftOval(width * 0.68f, height * 0.38f, width * 0.45f, height * 0.14f, (0x00E0F2FE) or (fAlpha shl 24))
                }
            }

            if (weather == SkyWeather.RAIN || weather == SkyWeather.THUNDERSTORM) {
                val dropCount = (12 + (weatherState.precipMm * 3f).toInt()).coerceIn(12, 28)
                val windSlant = width * (0.008f + (weatherState.windKmh / 65f).coerceIn(0f, 0.026f)) * windDir
                baselinePaint.strokeWidth = density * 0.9f
                baselinePaint.color = 0xFFE2E8F0.toInt()
                baselinePaint.alpha = (masterAlpha * 0.22f).toInt()
                for (rIdx in 0 until dropCount) {
                    val hDrop = abs(sin(rIdx * 12.9898 + 0.5)).toFloat()
                    val rProg = (((timeSec * (1.55 + hDrop * 0.35)) + rIdx * 0.19 + hDrop * 0.37) % 1.0 + 1.0) % 1.0
                    val rx = (hDrop * width) + (rProg.toFloat() * windSlant * 2.2f)
                    val ry = rProg.toFloat() * horizonY
                    canvas.drawLine(rx, ry, rx + windSlant, ry + height * 0.024f, baselinePaint)
                }
            }

            canvas.restore()

            // 4. 366-Day Living Landscape Engine (20 Worlds, Alpenglow, Biology, Lock<->Home Parallax)
            landscapeEngine.drawForeground(
                canvas = canvas,
                width = width,
                height = height,
                density = density,
                dayOfYear = cachedDayOfYear,
                sky = sky,
                circ = circ,
                weather = weatherState,
                sunX = sunX,
                sunY = sunY,
                moonX = moonX,
                moonY = moonY,
                lockBlend = lockBlend,
                timeSec = timeSec,
                masterAlpha = masterAlpha
            )
        }

        private fun drawNotebookTwoHostStudio(
            canvas: Canvas,
            state: ActiveTrackState,
            lockBlendVal: Float,
            primaryCol: Int,
            secondaryCol: Int,
            accentCol: Int,
            masterAlpha: Int
        ) {
            // Option 3 Hybrid Centerpiece: Layered Liquid-Silk Acoustic Ribbons + Soft Central Breathing Halo
            // 100% color-locked to the unified full-screen color wheel; zero blur, zero allocations, 120 Hz butter.
            val cx = width * 0.50f
            val cy = height * (0.50f + (0.56f - 0.50f) * lockBlendVal)
            val p = studioPhase
            val voiceBoost = 1f + (beatReactor.mid * 0.52f + beatReactor.overall * 0.34f) * beatReactor.liveMix
            val liveAmp = ((0.28f + 0.72f * eqAmp) * voiceBoost).coerceIn(0.22f, 1.45f)

            // 1. Soft central breathing halo (expands & contracts serenely behind the silk ribbons)
            val breath = 1.0f + 0.09f * sin(p * 0.95).toFloat()
            val haloRx = width * 0.42f * breath
            val haloRy = width * 0.21f * breath
            val haloA1 = (masterAlpha * 0.24f * liveAmp).toInt().coerceIn(0, 255)
            orbPaint.shader = getCachedSoftRadialShader((primaryCol and 0x00FFFFFF) or (haloA1 shl 24))
            canvas.save()
            try {
                canvas.translate(cx - width * 0.06f, cy)
                canvas.scale(haloRx, haloRy)
                canvas.drawCircle(0f, 0f, 1f, orbPaint)
            } finally {
                canvas.restore()
            }

            val haloA2 = (masterAlpha * 0.20f * liveAmp).toInt().coerceIn(0, 255)
            orbPaint.shader = getCachedSoftRadialShader((accentCol and 0x00FFFFFF) or (haloA2 shl 24))
            canvas.save()
            try {
                canvas.translate(cx + width * 0.07f, cy)
                canvas.scale(haloRx * 0.82f, haloRy * 0.85f)
                canvas.drawCircle(0f, 0f, 1f, orbPaint)
            } finally {
                orbPaint.shader = null
                canvas.restore()
            }

            // 2. Four overlapping translucent liquid-silk filled acoustic ribbons (Siri / Gemini Live style)
            val waveW = width * 0.88f
            val startX = cx - waveW * 0.5f
            val steps = 44
            for (layer in 0 until 4) {
                val lCol = when (layer) {
                    0 -> secondaryCol
                    1 -> primaryCol
                    2 -> accentCol
                    else -> ColorUtils.blendARGB(accentCol, Color.WHITE, 0.40f)
                }
                val freq = 1.65 + layer * 0.42
                val speed = if (layer % 2 == 0) (1.35 + layer * 0.22) else -(1.20 + layer * 0.20)
                val phaseOff = layer * 1.45
                val maxAmp = width * (0.088f - layer * 0.011f) * liveAmp
                val swell = 0.72f + 0.28f * sin(p * (0.85 + layer * 0.23) + phaseOff).toFloat()

                // Closed tapered silk ribbon: upper contour left->right, lower counter-phase contour right->left
                ribbonPath.reset()
                for (s in 0..steps) {
                    val u = s / steps.toFloat()
                    val x = startX + u * waveW
                    val env = sin(u * PI).toFloat().let { it * it }
                    val topY = cy - (0.35f + 0.65f * (0.5f + 0.5f * sin(u * PI * 2.0 * freq + p * speed + phaseOff).toFloat())) * maxAmp * swell * env
                    if (s == 0) ribbonPath.moveTo(x, topY) else ribbonPath.lineTo(x, topY)
                }
                for (s in steps downTo 0) {
                    val u = s / steps.toFloat()
                    val x = startX + u * waveW
                    val env = sin(u * PI).toFloat().let { it * it }
                    val botY = cy + (0.35f + 0.65f * (0.5f + 0.5f * sin(u * PI * 2.0 * (freq * 0.85) - p * speed * 0.9 + phaseOff + 1.1).toFloat())) * maxAmp * swell * env
                    ribbonPath.lineTo(x, botY)
                }
                ribbonPath.close()

                orbPaint.color = lCol
                orbPaint.alpha = (masterAlpha * (0.14f + layer * 0.038f)).toInt().coerceIn(0, 255)
                canvas.drawPath(ribbonPath, orbPaint)
            }

            // 3. Single delicate pearl-white luminous core filament gliding smoothly through the heart of the silk
            val coreAmp = width * 0.026f * liveAmp
            ribbonPath.reset()
            for (s in 0..steps) {
                val u = s / steps.toFloat()
                val x = startX + u * waveW
                val env = sin(u * PI).toFloat().let { it * it }
                val yOff = (sin(u * PI * 3.6 + p * 1.85) * 0.65 + sin(u * PI * 6.2 - p * 1.45) * 0.35).toFloat() * coreAmp * env
                if (s == 0) ribbonPath.moveTo(x, cy + yOff) else ribbonPath.lineTo(x, cy + yOff)
            }
            ribbonPaint.color = ColorUtils.blendARGB(accentCol, Color.WHITE, 0.58f)
            ribbonPaint.strokeWidth = density * 1.55f
            ribbonPaint.alpha = (masterAlpha * (0.48f + 0.36f * eqAmp)).toInt().coerceIn(0, 255)
            canvas.drawPath(ribbonPath, ribbonPaint)
        }

        private fun drawClassicalBadge(canvas: Canvas, cx: Float, y: Float, label: String, color: Int, masterAlpha: Int) {
            if (label.isBlank()) return
            studioTimerPaint.textSize = width * 0.028f
            studioTimerPaint.color = ColorUtils.blendARGB(color, Color.WHITE, 0.52f)
            studioTimerPaint.alpha = (masterAlpha * 0.78f).toInt().coerceIn(0, 255)
            canvas.drawText(label.uppercase(java.util.Locale.US), cx, y, studioTimerPaint)
        }

        private fun drawIndianClassicalResonance(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            vibrant: Int,
            primary: Int,
            brightTip: Int,
            badgeLabel: String,
            masterAlpha: Int
        ) {
            // Hybrid live-audio + organic golden-ratio breathing (seamless on Phone, Headphones & Alexa)
            val lMix = beatReactor.liveMix
            val orgBass = 0.32f + 0.28f * (0.5f + 0.5f * sin(studioPhase * 0.95).toFloat())
            val orgMid = 0.28f + 0.30f * (0.5f + 0.5f * sin(studioPhase * 1.53 + 1.1).toFloat())
            val orgTreb = 0.22f + 0.25f * (0.5f + 0.5f * sin(studioPhase * 2.27 + 2.4).toFloat())
            val bassE = (orgBass + (beatReactor.bass - orgBass) * lMix) * eqAmp
            val midE = (orgMid + (beatReactor.mid - orgMid) * lMix) * eqAmp
            val trebE = (orgTreb + (beatReactor.treble - orgTreb) * lMix) * eqAmp

            // 1. Warm sacred Tanpura core glow pulsing with bass / tabla bayan
            val coreR = width * (0.28f + 0.14f * bassE)
            val coreA = (masterAlpha * (0.22f + 0.24f * bassE)).toInt().coerceIn(0, 255)
            orbPaint.shader = getCachedSoftRadialShader((vibrant and 0x00FFFFFF) or (coreA shl 24))
            canvas.save()
            try {
                canvas.translate(cx, cy)
                canvas.scale(coreR, coreR)
                canvas.drawCircle(0f, 0f, 1f, orbPaint)
            } finally {
                orbPaint.shader = null
                canvas.restore()
            }

            // 2. 6 expanding concentric water-ripple resonance rings (calm during Alaap, luminous on Tabla/Jhala)
            val maxRingR = width * 0.42f
            val ringCount = 6
            baselinePaint.style = Paint.Style.STROKE
            for (rIdx in 0 until ringCount) {
                val prog = (((studioPhase * 0.18 + rIdx.toDouble() / ringCount) % 1.0 + 1.0) % 1.0).toFloat()
                val rad = width * 0.055f + prog * (maxRingR - width * 0.055f) * (0.88f + 0.22f * bassE)
                val fade = sin(prog * PI).toFloat().coerceIn(0f, 1f)
                val ringCol = ColorUtils.blendARGB(vibrant, brightTip, (1f - prog) * 0.65f)
                baselinePaint.color = ringCol
                baselinePaint.strokeWidth = density * (1.2f + (1f - prog) * 1.8f + midE * 1.2f)
                baselinePaint.alpha = (masterAlpha * fade * (0.24f + 0.52f * midE)).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, rad, baselinePaint)
            }

            // 3. Delicate 8-petal lotus harmonic wave around the core (sitar/bansuri melody shimmer)
            val petalSteps = 72
            val baseLotusR = width * (0.145f + 0.045f * midE)
            val petalAmp = width * (0.018f + 0.036f * (midE * 0.6f + trebE * 0.4f))
            ribbonPath.reset()
            for (s in 0..petalSteps) {
                val ang = (s.toFloat() / petalSteps) * (2.0 * PI)
                val rot = ang + studioPhase * 0.22
                val petal = sin(rot * 8.0).toFloat() * petalAmp + cos(rot * 4.0 - studioPhase * 0.6).toFloat() * (petalAmp * 0.35f)
                val rr = baseLotusR + petal
                val px = cx + cos(ang).toFloat() * rr
                val py = cy + sin(ang).toFloat() * rr
                if (s == 0) ribbonPath.moveTo(px, py) else ribbonPath.lineTo(px, py)
            }
            ribbonPath.close()
            ribbonPaint.color = brightTip
            ribbonPaint.strokeWidth = density * (1.6f + trebE * 1.1f)
            ribbonPaint.alpha = (masterAlpha * (0.35f + 0.48f * (midE + trebE) * 0.5f)).toInt().coerceIn(0, 255)
            canvas.drawPath(ribbonPath, ribbonPaint)

            // 4. Floating golden embers rising softly from the resonance center
            dotPaint.color = brightTip
            for (sp in 0 until 10) {
                val ph = (((studioPhase * 0.11 + sp * 0.113) % 1.0 + 1.0) % 1.0).toFloat()
                val fade = sin(ph * PI).toFloat().coerceIn(0f, 1f)
                val ang = sp * 0.628f + (studioPhase * 0.18).toFloat()
                val dist = width * (0.08f + ph * 0.34f)
                val sx = cx + cos(ang).toFloat() * dist
                val sy = cy + sin(ang).toFloat() * dist - ph * width * 0.06f
                dotPaint.alpha = (masterAlpha * fade * (0.30f + 0.55f * trebE)).toInt().coerceIn(0, 255)
                canvas.drawCircle(sx, sy, density * (1.4f + trebE * 1.4f), dotPaint)
            }

            drawClassicalBadge(canvas, cx, cy + maxRingR + width * 0.065f, badgeLabel, vibrant, masterAlpha)
        }

        private fun drawWesternClassicalRibbons(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            vibrant: Int,
            primary: Int,
            brightTip: Int,
            badgeLabel: String,
            masterAlpha: Int
        ) {
            val lMix = beatReactor.liveMix
            val orgBass = 0.30f + 0.26f * (0.5f + 0.5f * sin(studioPhase * 0.82).toFloat())
            val orgMid = 0.28f + 0.30f * (0.5f + 0.5f * sin(studioPhase * 1.34 + 0.7).toFloat())
            val orgTreb = 0.22f + 0.26f * (0.5f + 0.5f * sin(studioPhase * 1.96 + 1.9).toFloat())
            val bassE = (orgBass + (beatReactor.bass - orgBass) * lMix) * eqAmp
            val midE = (orgMid + (beatReactor.mid - orgMid) * lMix) * eqAmp
            val trebE = (orgTreb + (beatReactor.treble - orgTreb) * lMix) * eqAmp

            // 1. Concert-hall warm spotlight halo behind the flowing strings
            val haloRx = width * (0.46f + 0.08f * bassE)
            val haloRy = width * (0.20f + 0.06f * bassE)
            val haloA = (masterAlpha * (0.20f + 0.22f * bassE)).toInt().coerceIn(0, 255)
            orbPaint.shader = getCachedSoftRadialShader((vibrant and 0x00FFFFFF) or (haloA shl 24))
            canvas.save()
            try {
                canvas.translate(cx, cy)
                canvas.scale(haloRx, haloRy)
                canvas.drawCircle(0f, 0f, 1f, orbPaint)
            } finally {
                orbPaint.shader = null
                canvas.restore()
            }

            // 2. Five overlapping calligraphic violin-bow / piano-acoustic silk ribbons
            val spanW = width * 0.88f
            val startX = cx - spanW * 0.5f
            val steps = 48
            for (rIdx in 0 until 5) {
                val bandE = when (rIdx) {
                    0, 4 -> bassE
                    1, 3 -> midE
                    else -> trebE
                }
                val col = when (rIdx) {
                    2 -> brightTip
                    1, 3 -> vibrant
                    else -> ColorUtils.blendARGB(primary, vibrant, 0.55f)
                }
                val freq = 1.4 + rIdx * 0.42
                val speed = (if (rIdx % 2 == 0) 1.25 else -1.05) * (0.85 + rIdx * 0.12)
                val baseAmp = width * (0.042f + (2 - abs(rIdx - 2)) * 0.014f)
                val amp = baseAmp * (0.35f + 1.15f * bandE)
                val yBias = (rIdx - 2) * (width * 0.020f)

                ribbonPath.reset()
                for (s in 0..steps) {
                    val u = s / steps.toFloat()
                    val x = startX + u * spanW
                    val env = sin(u * PI).toFloat().let { it * it }
                    val w1 = sin(u * PI * 2.0 * freq + studioPhase * speed + rIdx * 0.9).toFloat()
                    val w2 = cos(u * PI * 1.5 * (freq + 0.3) - studioPhase * speed * 0.7).toFloat() * 0.35f
                    val y = cy + yBias + (w1 + w2) * amp * env
                    if (s == 0) ribbonPath.moveTo(x, y) else ribbonPath.lineTo(x, y)
                }
                ribbonPaint.color = col
                ribbonPaint.strokeWidth = density * (if (rIdx == 2) 2.4f else 1.55f)
                ribbonPaint.alpha = (masterAlpha * (0.28f + 0.56f * bandE)).toInt().coerceIn(0, 255)
                canvas.drawPath(ribbonPath, ribbonPaint)
            }

            // 3. Soft shimmering acoustic motes along the ribbon arc
            dotPaint.color = brightTip
            for (sp in 0 until 8) {
                val u = (((sp * 0.137 + studioPhase * 0.06) % 1.0 + 1.0) % 1.0).toFloat()
                val env = sin(u * PI).toFloat().coerceIn(0f, 1f)
                val sx = startX + u * spanW
                val sy = cy + sin(u * PI * 3.0 + studioPhase * 1.1 + sp).toFloat() * width * (0.06f + 0.06f * midE) * env
                dotPaint.alpha = (masterAlpha * env * (0.28f + 0.52f * trebE)).toInt().coerceIn(0, 255)
                canvas.drawCircle(sx, sy, density * (1.3f + trebE * 1.4f), dotPaint)
            }

            drawClassicalBadge(canvas, cx, cy + width * 0.25f, badgeLabel, vibrant, masterAlpha)
        }

        private fun drawInstrumentalStudio(
            canvas: Canvas,
            state: ActiveTrackState,
            lockBlend: Float,
            timeSec: Double,
            accent: Int,
            primary: Int,
            masterAlpha: Int,
            isFocusMode: Boolean = false
        ) {
            val cx = width * 0.50f
            val cy = height * (0.505f + (0.565f - 0.505f) * lockBlend)
            val mood = if (state === activeState) currentClassicalMood else ClassicalMoodDetector.detect(state.title, state.artist)
            val baseVibrant = boostLyricAccent(accent)
            val vibrant = if (mood.moodTintColor != 0) {
                ColorUtils.blendARGB(baseVibrant, mood.moodTintColor, 0.38f)
            } else baseVibrant
            val brightTip = ColorUtils.blendARGB(vibrant, Color.WHITE, 0.46f)
            val focusScale = if (isFocusMode) 0.58f else 1.0f

            // Automatic Concert-Stage Depth Halo behind instrumental visuals (zero allocations, beat-breathing)
            if (eqAmp > 0.02f) {
                val stagePulse = 1.0f + (beatReactor.bass * 0.20f + beatReactor.beatHit * 0.14f) * beatReactor.liveMix
                val stageRx = width * 0.46f * stagePulse
                val stageRy = width * 0.34f * stagePulse
                val stageA = (masterAlpha * (if (isFocusMode) 0.12f else 0.22f) * eqAmp).toInt().coerceIn(0, 255)
                orbPaint.shader = getCachedSoftRadialShader((primary and 0x00FFFFFF) or (stageA shl 24))
                canvas.save()
                try {
                    canvas.translate(cx, cy)
                    canvas.scale(stageRx, stageRy)
                    canvas.drawCircle(0f, 0f, 1f, orbPaint)
                } finally {
                    orbPaint.shader = null
                    canvas.restore()
                }
            }

            if (!isFocusMode && mood.style == InstrumentalStyle.INDIAN_CLASSICAL) {
                drawIndianClassicalResonance(canvas, cx, cy, vibrant, primary, brightTip, mood.badgeLabel, masterAlpha)
                return
            }
            if (!isFocusMode && mood.style == InstrumentalStyle.WESTERN_CLASSICAL) {
                drawWesternClassicalRibbons(canvas, cx, cy, vibrant, primary, brightTip, mood.badgeLabel, masterAlpha)
                return
            }

            // 1. Soft breathing radial aura
            if (eqAmp > 0.02f) {
                val auraBreath = 1.0f + 0.12f * sin(studioPhase * 1.15).toFloat()
                val auraRx = width * 0.44f * auraBreath
                val auraRy = width * 0.18f * auraBreath
                val auraAlpha = (masterAlpha * (if (isFocusMode) 0.16f else 0.28f) * eqAmp).toInt().coerceIn(0, 255)
                orbPaint.shader = getCachedSoftRadialShader((vibrant and 0x00FFFFFF) or (auraAlpha shl 24))
                canvas.save()
                try {
                    canvas.translate(cx, cy)
                    canvas.scale(auraRx, auraRy)
                    canvas.drawCircle(0f, 0f, 1f, orbPaint)
                } finally {
                    orbPaint.shader = null
                    canvas.restore()
                }
            }

            // 2. Two silky background harmonic ribbons weaving behind the spectrum
            val spanW = width * 0.84f
            val startX = cx - spanW * 0.5f
            val steps = 40
            for (rIdx in 0 until 2) {
                val rCol = if (rIdx == 0) vibrant else primary
                val amp = width * (0.048f + rIdx * 0.014f) * (0.25f + 0.75f * eqAmp) * focusScale
                val freq = 2.0 + rIdx * 0.7
                val speed = (if (rIdx == 0) 2.1 else -1.7)
                ribbonPath.reset()
                for (s in 0..steps) {
                    val u = s / steps.toFloat()
                    val x = startX + u * spanW
                    val env = sin(u * PI).toFloat().let { it * it }
                    val yOff = sin(u * PI * 2.0 * freq + studioPhase * speed).toFloat() * amp * env
                    if (s == 0) ribbonPath.moveTo(x, cy + yOff) else ribbonPath.lineTo(x, cy + yOff)
                }
                ribbonPaint.color = rCol
                ribbonPaint.strokeWidth = density * 1.7f
                ribbonPaint.alpha = (masterAlpha * 0.34f * focusScale).toInt().coerceIn(0, 255)
                canvas.drawPath(ribbonPath, ribbonPaint)
            }

            // 3. 24-bar symmetric rounded-pill harmonic spectrum (120 Hz zero-allocation)
            val barCount = 24
            val specW = width * 0.76f
            val barStep = specW / (barCount - 1)
            val barStartX = cx - specW * 0.5f
            val maxHalfH = width * 0.115f * focusScale
            eqBarPaint.strokeCap = Paint.Cap.ROUND
            eqBarPaint.strokeWidth = density * 3.8f

            for (b in 0 until barCount) {
                val u = b / (barCount - 1f) // 0..1
                val bell = sin(u * PI).toFloat()
                val sym = abs(u - 0.5f) * 2f // 0 at center, 1 at edges
                val wave1 = 0.5f + 0.5f * sin(studioPhase * 3.1 - sym * 5.2).toFloat()
                val wave2 = 0.5f + 0.5f * sin(studioPhase * 4.7 + b * 0.65).toFloat()
                val organic = (0.16f + 0.84f * (0.62f * wave1 + 0.38f * wave2) * eqAmp) * bell
                val kickBoost = (1f + beatReactor.beatHit * 0.42f * (1f - sym * 0.65f))
                val liveVal = (0.06f + 0.94f * beatReactor.bins24[b] * kickBoost * eqAmp) * (0.48f + 0.52f * bell)
                val energy = (organic + (liveVal - organic) * beatReactor.liveMix).coerceIn(0.05f, 1.25f)
                val halfH = (density * 3.5f + maxHalfH * 1.15f * energy)
                val bx = barStartX + b * barStep

                // Soft translucent bloom under-stroke (zero Gaussian blur cost) + crisp bright core bar
                val barCol = ColorUtils.blendARGB(vibrant, brightTip, (energy * 0.85f).coerceIn(0f, 1f))
                if (energy > 0.28f) {
                    eqBarPaint.color = vibrant
                    eqBarPaint.strokeWidth = density * 8.6f
                    eqBarPaint.alpha = (masterAlpha * 0.20f * energy).toInt().coerceIn(0, 255)
                    canvas.drawLine(bx, cy - halfH, bx, cy + halfH, eqBarPaint)
                }
                eqBarPaint.strokeWidth = density * 3.8f
                eqBarPaint.color = barCol
                eqBarPaint.alpha = (masterAlpha * (0.42f + 0.56f * energy)).toInt().coerceIn(0, 255)
                canvas.drawLine(bx, cy - halfH, bx, cy + halfH, eqBarPaint)
            }

            // 4. Subtle rising ambient sparks in album's vibrant glow
            if (eqAmp > 0.1f && !isFocusMode) {
                for (sp in 0 until 8) {
                    val phase = (((studioPhase * 0.14 + sp * 0.137) % 1.0 + 1.0) % 1.0).toFloat()
                    val fade = sin(phase * PI).toFloat().coerceIn(0f, 1f)
                    val sx = cx + sin(sp * 2.4 + studioPhase * 0.6).toFloat() * width * 0.34f
                    val sy = cy + width * 0.08f - phase * width * 0.24f
                    dotPaint.color = brightTip
                    dotPaint.alpha = (masterAlpha * 0.55f * fade * eqAmp).toInt().coerceIn(0, 255)
                    canvas.drawCircle(sx, sy, density * (1.3f + (sp % 3) * 0.5f), dotPaint)
                }
            }
        }

        private fun stepLiveNotation(dtSec: Float, isPlaying: Boolean) {
            if (!isPlaying) {
                stringPluckAmp *= kotlin.math.exp(-dtSec * 4.0f)
                tablaRippleAlpha *= kotlin.math.exp(-dtSec * 2.5f)
                val decay = kotlin.math.exp(-dtSec * 3.0f)
                for (i in 0 until 8) swaraGlow[i] *= decay
                return
            }

            // 1. Stationary 8-Swara Illuminated Scale with 320ms harmonic stability hold (zero erratic jumping!)
            val rawTargetIdx = if (beatReactor.liveMix > 0.20f) {
                val base = chromaticToScale[beatReactor.dominantSwaraIndex.coerceIn(0, 11)]
                if (base == 0 && beatReactor.dominantOctave >= 2) 7 else base
            } else {
                calmFallbackTimer += dtSec
                if (calmFallbackTimer >= 2.6f) {
                    calmFallbackTimer = 0f
                    calmFallbackStep = (calmFallbackStep + 1) % 10
                }
                serenePathBuf[calmFallbackStep]
            }
            if (rawTargetIdx == pendingScaleIdx) {
                pendingScaleHoldSec += dtSec
                if (pendingScaleHoldSec >= 0.32f) {
                    activeScaleIdx = pendingScaleIdx
                }
            } else {
                pendingScaleIdx = rawTargetIdx
                pendingScaleHoldSec = 0f
            }
            val riseK = 1f - kotlin.math.exp(-dtSec * 2.4f)
            val fallK = 1f - kotlin.math.exp(-dtSec * 1.3f)
            for (i in 0 until 8) {
                val tgt = if (i == activeScaleIdx) 1f else 0f
                val k = if (tgt > swaraGlow[i]) riseK else fallK
                swaraGlow[i] += (tgt - swaraGlow[i]) * k
            }

            // Gentle plucked tanpura string & unhurried tabla resonance ripple
            stringPluckAmp = maxOf(
                stringPluckAmp * kotlin.math.exp(-dtSec * 2.6f),
                (beatReactor.noteOnset * 0.48f + beatReactor.mid * 0.34f) * beatReactor.liveMix
            ).coerceIn(0f, 0.85f)

            if (beatReactor.beatHit * beatReactor.liveMix > 0.42f && tablaRippleAlpha < 0.25f) {
                tablaRippleRadius = 0.01f
                tablaRippleAlpha = (0.45f + beatReactor.beatHit * 0.40f).coerceIn(0f, 0.85f)
            }
            if (tablaRippleAlpha > 0.01f) {
                tablaRippleRadius += dtSec * 0.34f
                tablaRippleAlpha *= kotlin.math.exp(-dtSec * 1.4f)
                if (tablaRippleRadius > 1.0f) tablaRippleAlpha = 0f
            }

            // 2. Serene, unhurried Western 5-Line Staff note glide (2.6x calmer than v22.2!)
            val staffSpeed = 0.062f + beatReactor.overall * beatReactor.liveMix * 0.018f
            for (i in 0 until notationSlotCount) {
                if (noteSlotX[i] >= 0f) {
                    noteSlotX[i] -= staffSpeed * dtSec
                    if (noteSlotX[i] < -0.08f) noteSlotX[i] = -1f
                }
            }
            noteSpawnTimer += dtSec
            val spawnInterval = if (beatReactor.liveMix > 0.2f && beatReactor.noteOnset > 0.45f) 1.05f else 1.55f
            if (noteSpawnTimer >= spawnInterval) {
                noteSpawnTimer = 0f
                val slot = noteNextSlot % notationSlotCount
                noteNextSlot++
                noteSlotX[slot] = 1.04f
                if (beatReactor.liveMix > 0.25f) {
                    noteSlotPitch[slot] = beatReactor.dominantPitchNorm.coerceIn(0.10f, 0.90f)
                    noteSlotKind[slot] = when {
                        beatReactor.overall < 0.24f && noteNextSlot % 3 == 0 -> 3 // whole note + fermata
                        beatReactor.beatHit > 0.45f -> 2 // half note
                        beatReactor.treble > 0.45f -> 1 // beamed eighth pair
                        noteNextSlot % 5 == 0 -> 4 // sharp + quarter
                        noteNextSlot % 7 == 0 -> 5 // flat + quarter
                        else -> 0 // quarter note
                    }
                } else {
                    noteSlotPitch[slot] = sereneStaffBuf[noteNextSlot % sereneStaffBuf.size]
                    noteSlotKind[slot] = sereneKindsBuf[noteNextSlot % sereneKindsBuf.size]
                }
            }
        }

        private fun drawBottomBeatHorizon(
            canvas: Canvas,
            lockBlend: Float,
            accent: Int,
            primary: Int,
            masterAlpha: Int
        ) {
            if (eqAmp < 0.05f) return
            // Cleanly visible in the open band between page dots and bottom dock icons
            val baseY = height * (0.862f - 0.045f * lockBlend)
            val barCount = 24
            val spanW = width * 0.80f
            val startX = (width - spanW) * 0.5f
            val step = spanW / (barCount - 1)
            val maxH = width * 0.036f * eqAmp
            val vibrant = boostLyricAccent(accent)
            val tipCol = ColorUtils.blendARGB(vibrant, Color.WHITE, 0.58f)

            eqBarPaint.strokeCap = Paint.Cap.ROUND
            eqBarPaint.strokeWidth = density * 2.8f
            for (b in 0 until barCount) {
                val u = b / (barCount - 1f)
                val bell = sin(u * PI).toFloat()
                val organic = (0.15f + 0.45f * (0.5f + 0.5f * sin(studioPhase * 3.2 + b * 0.55).toFloat())) * bell
                val liveVal = (0.08f + 0.92f * beatReactor.bins24[b] * (1f + beatReactor.beatHit * 0.45f)) * (0.45f + 0.55f * bell)
                val energy = (organic + (liveVal - organic) * beatReactor.liveMix).coerceIn(0.05f, 1.25f)
                val h = density * 2.5f + maxH * energy
                val bx = startX + b * step
                eqBarPaint.color = ColorUtils.blendARGB(primary, tipCol, (energy * 0.85f).coerceIn(0f, 1f))
                eqBarPaint.alpha = (masterAlpha * (0.28f + 0.52f * energy) * eqAmp).toInt().coerceIn(0, 255)
                canvas.drawLine(bx, baseY - h, bx, baseY + h * 0.32f, eqBarPaint)
            }
        }

        private fun saturateVelvet(color: Int, satBoost: Float = 1.28f, valScale: Float = 0.56f): Int {
            val hsv = velvetHsvBuf
            Color.colorToHSV(color, hsv)
            if (hsv[1] < 0.14f) {
                // Monochrome / dark charcoal cover -> sleek obsidian velvet preserving natural warmth (zero artificial teal!)
                hsv[1] = (hsv[1] * 1.10f).coerceIn(0.04f, 0.14f)
                hsv[2] = (hsv[2] * valScale).coerceIn(0.08f, 0.18f)
            } else {
                hsv[1] = (hsv[1] * satBoost).coerceIn(0.34f, 0.96f)
                hsv[2] = (hsv[2] * valScale).coerceIn(0.14f, 0.46f)
            }
            return Color.HSVToColor(hsv)
        }

        private fun drawLiquidLightMesh(
            canvas: Canvas,
            timeSec: Double,
            primary: Int,
            secondary: Int,
            accent: Int,
            masterAlpha: Int,
            lyricsActive: Boolean = false
        ) {
            // BeatWall v25.0 — Deep Velvet Saturated OLED Color World
            val w = width.toFloat()
            val h = height.toFloat()
            val deepP = saturateVelvet(primary, 1.32f, 0.46f)
            val deepS = saturateVelvet(secondary, 1.30f, 0.44f)
            val deepA = saturateVelvet(accent, 1.36f, 0.54f)
            val glowHi = saturateVelvet(accent, 1.20f, 0.68f)

            val a1 = (masterAlpha * 0.44f).toInt().coerceIn(0, 255)
            val a2 = (masterAlpha * 0.36f).toInt().coerceIn(0, 255)
            val a3 = (masterAlpha * 0.32f).toInt().coerceIn(0, 255)
            val a4 = (masterAlpha * 0.20f).toInt().coerceIn(0, 255)

            val orbCount = if (lyricsActive || cachedThermalThrottled) 3 else 4
            for (idx in 0 until orbCount) {
                val ox: Float
                val oy: Float
                val rad: Float
                val col: Int
                when (idx) {
                    0 -> {
                        ox = w * (0.22f + 0.18f * sin(timeSec * 0.19).toFloat())
                        oy = h * (0.24f + 0.14f * cos(timeSec * 0.14).toFloat())
                        rad = w * 0.82f
                        col = (deepP and 0x00FFFFFF) or (a1 shl 24)
                    }
                    1 -> {
                        ox = w * (0.80f + 0.16f * cos(timeSec * 0.15 + 1.1).toFloat())
                        oy = h * (0.46f + 0.15f * sin(timeSec * 0.12 + 0.7).toFloat())
                        rad = w * 0.78f
                        col = (deepS and 0x00FFFFFF) or (a2 shl 24)
                    }
                    2 -> {
                        ox = w * (0.48f + 0.22f * sin(timeSec * 0.11 + 2.4).toFloat())
                        oy = h * (0.78f + 0.09f * cos(timeSec * 0.17 + 1.9).toFloat())
                        rad = w * 0.86f
                        col = (deepA and 0x00FFFFFF) or (a3 shl 24)
                    }
                    else -> {
                        ox = w * (0.58f + 0.20f * cos(timeSec * 0.09 + 3.8).toFloat())
                        oy = h * (0.18f + 0.10f * sin(timeSec * 0.13 + 2.8).toFloat())
                        rad = w * 0.60f
                        col = (glowHi and 0x00FFFFFF) or (a4 shl 24)
                    }
                }
                backlightPaint.shader = getCachedSoftRadialShader(col)
                canvas.save()
                try {
                    canvas.translate(ox, oy)
                    canvas.scale(rad, rad)
                    canvas.drawCircle(0f, 0f, 1f, backlightPaint)
                } finally {
                    backlightPaint.shader = null
                    canvas.restore()
                }
            }
        }

        private fun isInstrumentalFillerLine(text: String): Boolean {
            val cleaned = text.trim()
            if (cleaned.isEmpty()) return true
            for (ch in cleaned) {
                if (ch.isLetterOrDigit()) return false
            }
            return true
        }

        private fun isVocalLineActive(state: ActiveTrackState?): Boolean {
            if (state == null || state.isNotebookLm || !state.showLyrics || state.lyrics.isEmpty()) return false
            val lines = state.lyrics
            val posMs = state.currentPositionMs()
            val firstVocalIdx = lines.indexOfFirst { !isInstrumentalFillerLine(it.text) }
            if (firstVocalIdx < 0) return false
            // Long instrumental intro: show serene silk ribbons + gliding swaras until 1.4s before vocals enter
            if (posMs < lines[firstVocalIdx].timeMs - 1400L) return false

            var curIdx = -1
            for (i in lines.indices) {
                if (lines[i].timeMs <= posMs) curIdx = i else break
            }
            if (curIdx < 0) return true
            if (isInstrumentalFillerLine(lines[curIdx].text)) {
                // If next vocal line is still >1.4s away, show serene silk ribbons during this instrumental interlude
                val nextVocal = lines.drop(curIdx + 1).firstOrNull { !isInstrumentalFillerLine(it.text) }
                if (nextVocal == null || posMs < nextVocal.timeMs - 1400L) return false
            }
            return true
        }

        private fun drawCinemaVignette(canvas: Canvas, masterAlpha: Int) {
            if (width <= 0 || height <= 0) return
            if (vignetteW != width || vignetteH != height) {
                vignetteW = width
                vignetteH = height
                val cx = width * 0.50f
                val cy = height * 0.46f
                val radius = kotlin.math.hypot(width.toDouble(), height.toDouble()).toFloat() * 0.62f
                vignettePaint.shader = RadialGradient(
                    cx, cy, radius.coerceAtLeast(1f),
                    intArrayOf(0x00000000, 0x00000000, 0x2605070D, 0x5C04060C),
                    floatArrayOf(0f, 0.50f, 0.78f, 1.0f),
                    Shader.TileMode.CLAMP
                )
            }
            vignettePaint.alpha = masterAlpha
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), vignettePaint)
        }

        private fun drawWeightlessLightMotes(canvas: Canvas, accent: Int, masterAlpha: Int) {
            // 16 tiny out-of-focus luminous dust motes drifting lazily upward in the song's warm accent
            val w = width.toFloat()
            val h = height.toFloat()
            val warmMote = ColorUtils.blendARGB(accent, Color.WHITE, 0.58f)
            val moteCount = 16
            for (i in 0 until moteCount) {
                val seed = i * 1.61803398875
                val speed = 0.014 + (i % 5) * 0.0045
                val progress = ((seed * 0.37 + motePhase * speed) % 1.0 + 1.0) % 1.0
                val y = h * (1.04f - progress.toFloat() * 1.12f)
                val baseX = ((seed * 0.73 + (i * 0.19)) % 1.0).toFloat()
                val driftX = sin(motePhase * (0.28 + (i % 4) * 0.09) + seed * 4.0).toFloat() * (w * 0.035f)
                val x = w * (0.06f + 0.88f * baseX) + driftX

                // Smooth fade in at bottom & fade out at top so no mote ever pops
                val edgeFade = sin(progress * PI).toFloat().coerceIn(0f, 1f)
                val shimmer = 0.70f + 0.30f * sin(motePhase * (0.7 + (i % 3) * 0.25) + i * 2.1).toFloat()
                val alpha = (masterAlpha * (0.14f + 0.16f * calmSwell) * edgeFade * shimmer).toInt().coerceIn(0, 255)
                if (alpha < 4) continue

                val radius = density * (3.2f + (i % 5) * 2.4f)
                orbPaint.shader = getCachedSoftRadialShader((warmMote and 0x00FFFFFF) or (alpha shl 24))
                canvas.save()
                try {
                    canvas.translate(x, y)
                    canvas.scale(radius, radius)
                    canvas.drawCircle(0f, 0f, 1f, orbPaint)
                } finally {
                    orbPaint.shader = null
                    canvas.restore()
                }
            }
        }

        private fun drawStillWaterRipples(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            vibrant: Int,
            brightTip: Int,
            masterAlpha: Int
        ) {
            // 1–2 hair-thin concentric ripples expanding calmly over 5.4s like a single drop on dark water
            baselinePaint.style = Paint.Style.STROKE
            baselinePaint.color = ColorUtils.blendARGB(vibrant, brightTip, 0.50f)
            for (r in 0 until 2) {
                val p = waterRippleAge[r]
                if (p < 0f || p >= 1f) continue
                val easeOut = 1f - (1f - p) * (1f - p)
                val radius = width * (0.04f + 0.40f * easeOut)
                val fade = sin(p * PI).toFloat().coerceAtLeast(0f) * (1f - p * 0.65f)
                val alpha = (masterAlpha * 0.26f * fade).toInt().coerceIn(0, 255)
                if (alpha < 3) continue
                baselinePaint.strokeWidth = density * (1.25f - 0.55f * p)
                baselinePaint.alpha = alpha
                canvas.drawCircle(cx, cy, radius, baselinePaint)
            }
        }

        private fun harmonizeGenreAccent(state: ActiveTrackState, genreMood: ClassicalMood, accent: Int): Int {
            // BeatWall v24.4 — Pure Vibrant Album-Art Colors First (only a whisper 14% warmth for classical/sacred)
            return when (genreMood.style) {
                InstrumentalStyle.INDIAN_CLASSICAL -> {
                    val target = if (genreMood.moodTintColor != 0) genreMood.moodTintColor else 0xFFF59E0B.toInt()
                    ColorUtils.blendARGB(accent, target, 0.14f)
                }
                InstrumentalStyle.SANSKRIT_DEVOTIONAL -> ColorUtils.blendARGB(accent, 0xFFF59E0B.toInt(), 0.14f)
                InstrumentalStyle.WESTERN_CLASSICAL -> ColorUtils.blendARGB(accent, 0xFF93C5FD.toInt(), 0.14f)
                InstrumentalStyle.GENERAL -> accent
            }
        }

        private fun loadGenreBackdrop(assetFile: String): Bitmap? {
            if (backdropCacheKey0 == assetFile && backdropCacheBmp0 != null && backdropCacheBmp0?.isRecycled == false) {
                return backdropCacheBmp0
            }
            if (backdropCacheKey1 == assetFile && backdropCacheBmp1 != null && backdropCacheBmp1?.isRecycled == false) {
                return backdropCacheBmp1
            }
            // Evict oldest slot (1), shift slot 0 -> slot 1, decode into slot 0
            try { backdropCacheBmp1?.recycle() } catch (_: Throwable) {}
            backdropCacheBmp1 = backdropCacheBmp0
            backdropCacheKey1 = backdropCacheKey0
            backdropCacheBmp0 = null
            backdropCacheKey0 = assetFile
            return try {
                applicationContext.assets.open("backdrops/$assetFile").use { stream ->
                    // BeatWall v25.2 — RGB_565 cuts backdrop RAM & GPU texture bandwidth by 50% (opaque SCREEN-blended worlds!)
                    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
                    val bmp = BitmapFactory.decodeStream(stream, null, opts)
                    backdropCacheBmp0 = bmp
                    bmp
                }
            } catch (_: Throwable) {
                null
            }
        }

        private fun selectBackdropAsset(state: ActiveTrackState, genreMood: ClassicalMood): String? {
            // BeatWall v25.1 — 14 Immersive Dark-OLED Musical Worlds (blended via SCREEN over rich velvet album colors!)
            val hay = "${state.title} ${state.artist}".lowercase(Locale.US)
            val h = (state.trackKey.hashCode() and 0x7FFFFFFF) % 100

            val isBansuri = hay.contains("bansuri") || hay.contains("flute") || hay.contains("murali") ||
                hay.contains("hariprasad") || hay.contains("rakesh chaurasia") || hay.contains("ronu majumdar") ||
                hay.contains("venu")

            return when (genreMood.style) {
                InstrumentalStyle.SANSKRIT_DEVOTIONAL -> {
                    when {
                        isBansuri || ((hay.contains("krishna") || hay.contains("krishnaye") || hay.contains("radha") ||
                            hay.contains("govinda") || hay.contains("vasudev")) && h < 50) -> "golden_bansuri.webp"
                        hay.contains("lotus") || hay.contains("kamal") || hay.contains("padma") -> "lotus_resonance.webp"
                        else -> "sanskrit_temple.webp"
                    }
                }
                InstrumentalStyle.INDIAN_CLASSICAL -> {
                    if (isBansuri) "golden_bansuri.webp" else "indian_sitar.webp"
                }
                InstrumentalStyle.WESTERN_CLASSICAL -> {
                    when {
                        hay.contains("symphony") || hay.contains("orchestra") || hay.contains("philharmonic") ||
                            hay.contains("concerto") || hay.contains("requiem") || hay.contains("overture") ||
                            hay.contains("opera") || hay.contains("cinematic") -> "golden_grand_hall.webp"
                        else -> "western_piano.webp"
                    }
                }
                InstrumentalStyle.GENERAL -> {
                    val isHighEnergy = hay.contains("edm") || hay.contains("dj") || hay.contains("remix") ||
                        hay.contains("party") || hay.contains("dance") || hay.contains("club") ||
                        hay.contains("workout") || hay.contains("rock") || hay.contains("metal") ||
                        hay.contains("rap") || hay.contains("hip hop") || hay.contains("hip-hop") ||
                        hay.contains("trance") || hay.contains("mashup") || hay.contains("anthem") ||
                        hay.contains("vaathi") || hay.contains("kuthu") || hay.contains("take on me") ||
                        hay.contains("a-ha") || hay.contains("africa") || hay.contains("toto") ||
                        hay.contains("pop") || hay.contains("synth") || hay.contains("electronic") ||
                        hay.contains("disco") || hay.contains("funk") || hay.contains("beat")
                    when {
                        isBansuri -> "golden_bansuri.webp"
                        isHighEnergy -> when {
                            h < 56 -> "neon_electric_pulse.webp"
                            h < 82 -> "celestial_silk.webp"
                            else -> "cosmic_drift.webp"
                        }
                        hay.contains("rain") || hay.contains("barish") || hay.contains("baarish") ||
                            hay.contains("barsaat") || hay.contains("barsat") ||
                            hay.contains("monsoon") || hay.contains("lofi") || hay.contains("lo-fi") ||
                            hay.contains("chillhop") -> "rainy_vibes.webp"
                        hay.contains("forest") || hay.contains("nature") || hay.contains("grove") ||
                            hay.contains("meditat") || hay.contains("zen") || hay.contains("healing") -> "sacred_grove.webp"
                        hay.contains("moon") || hay.contains("chaand") || hay.contains("chand") ||
                            hay.contains("sleep") || hay.contains("lullaby") || hay.contains("soothing") ||
                            hay.contains("tranquil") -> "moonlit_water.webp"
                        hay.contains("aurora") || hay.contains("ambient") || hay.contains("chill") ||
                            hay.contains("sky") || hay.contains("dream") -> "aurora_skies.webp"
                        hay.contains("cosmic") || hay.contains("space") || hay.contains("galaxy") ||
                            hay.contains("star") -> "cosmic_drift.webp"
                        hay.contains("autumn") || hay.contains("acoustic") || hay.contains("unplugged") ||
                            hay.contains("indie") || hay.contains("folk") || hay.contains("stripped") -> "seasonal_mood.webp"
                        hay.contains("orchestra") || hay.contains("symphony") || hay.contains("cinematic") ||
                            hay.contains("soundtrack") || hay.contains("epic") || hay.contains("hans zimmer") -> "golden_grand_hall.webp"
                        hay.contains("lotus") || hay.contains("pyaar") || hay.contains("ishq") ||
                            hay.contains("mohabbat") || (hay.contains("dil") && h < 45) -> "lotus_resonance.webp"
                        else -> when {
                            h < 32 -> "celestial_silk.webp"
                            h < 58 -> "neon_electric_pulse.webp"
                            h < 76 -> "aurora_skies.webp"
                            h < 90 -> "cosmic_drift.webp"
                            else -> "seasonal_mood.webp"
                        }
                    }
                }
            }
        }

        private fun drawAudioReactiveWorldGlow(
            canvas: Canvas,
            worldAsset: String?,
            vibrant: Int,
            brightTip: Int,
            alpha: Int
        ) {
            if (alpha < 10) return
            val beatPulse = (0.35f + calmBass * 0.45f + calmSwell * 0.20f).coerceIn(0.25f, 1.0f)
            val isWarmTemple = (worldAsset == "sanskrit_temple.webp" || worldAsset == "indian_sitar.webp" ||
                worldAsset == "golden_bansuri.webp" || worldAsset == "golden_grand_hall.webp")
            val glowRgb = if (isWarmTemple) {
                ColorUtils.blendARGB(0xFFF59E0B.toInt(), brightTip, 0.25f) and 0x00FFFFFF
            } else {
                ColorUtils.blendARGB(vibrant, brightTip, 0.30f) and 0x00FFFFFF
            }
            val glowA = ((alpha * 0.22f * beatPulse).toInt().coerceIn(0, 72)) and 0xF0
            if (glowA <= 0) return
            val gx = width * 0.50f
            val gy = height * (if (isWarmTemple) 0.72f else 0.58f)
            val rad = width * (0.48f + 0.14f * beatPulse)
            orbPaint.shader = getCachedSoftRadialShader(glowRgb or (glowA shl 24))
            canvas.save()
            try {
                canvas.translate(gx, gy)
                canvas.scale(rad, rad)
                canvas.drawCircle(0f, 0f, 1f, orbPaint)
            } finally {
                orbPaint.shader = null
                canvas.restore()

            }
        }

        private fun drawNoLyricEditorialCaption(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            genreMood: ClassicalMood,
            worldAsset: String?,
            vibrant: Int,
            brightTip: Int,
            alpha: Int
        ) {
            val label = genreMood.badgeLabel.ifBlank {
                when (worldAsset) {
                    "golden_bansuri.webp" -> "Bansuri · Serene Melody"
                    "indian_sitar.webp" -> "Indian Classical · Resonance"
                    "sanskrit_temple.webp" -> "Sacred Chant · Sanctuary"
                    "western_piano.webp" -> "Grand Piano · Nocturne"
                    "golden_grand_hall.webp" -> "Orchestral · Concert Hall"
                    "rainy_vibes.webp" -> "Rainy Mood · Quiet Drift"
                    "sacred_grove.webp" -> "Sacred Grove · Stillness"
                    "moonlit_water.webp" -> "Moonlit Water · Calm"
                    "lotus_resonance.webp" -> "Lotus · Tranquil Flow"
                    "aurora_skies.webp" -> "Ambient Horizon"
                    "cosmic_drift.webp" -> "Deep Space · Drift"
                    "neon_electric_pulse.webp" -> "Vibrant Pulse"
                    "seasonal_mood.webp" -> "Acoustic · Warm Echo"
                    else -> ""
                }
            }
            if (label.isBlank()) return
            val prevTf = swaraPaint.typeface
            val prevSz = swaraPaint.textSize
            swaraPaint.typeface = fontEditorialItalic
            swaraPaint.textSize = width * 0.040f
            swaraPaint.color = ColorUtils.blendARGB(brightTip, 0xFFFFF8E7.toInt(), 0.65f)
            swaraPaint.alpha = (alpha * 0.72f).toInt().coerceIn(0, 195)
            val textW = swaraPaint.measureText(label)
            canvas.drawText(label, cx, cy, swaraPaint)

            // Whisper-thin editorial hairline accents flanking the caption
            val lineGap = density * 12f
            val lineLen = width * 0.075f
            val lineY = cy - swaraPaint.textSize * 0.28f
            ribbonPaint.style = Paint.Style.STROKE
            ribbonPaint.strokeCap = Paint.Cap.ROUND
            ribbonPaint.strokeWidth = density * 0.9f
            ribbonPaint.color = ColorUtils.blendARGB(vibrant, 0xFFFFE082.toInt(), 0.45f)
            ribbonPaint.alpha = (alpha * 0.36f).toInt().coerceIn(0, 96)
            val leftEnd = cx - textW * 0.5f - lineGap
            val rightStart = cx + textW * 0.5f + lineGap
            if (leftEnd - lineLen > width * 0.06f) {
                canvas.drawLine(leftEnd - lineLen, lineY, leftEnd, lineY, ribbonPaint)
                canvas.drawLine(rightStart, lineY, rightStart + lineLen, lineY, ribbonPaint)
            }
            swaraPaint.typeface = prevTf
            swaraPaint.textSize = prevSz
        }

        private fun drawWorldMicroAtmosphere(
            canvas: Canvas,
            worldAsset: String?,
            vibrant: Int,
            brightTip: Int,
            timeSec: Double,
            alpha: Int
        ) {
            if (alpha < 10) return
            val w = width.toFloat()
            val h = height.toFloat()
            when (worldAsset) {
                "rainy_vibes.webp" -> {
                    // Delicate diagonal warm-bokeh rain streaks drifting down the glass
                    val count = if (cachedThermalThrottled) 10 else 16
                    ribbonPaint.style = Paint.Style.STROKE
                    ribbonPaint.strokeCap = Paint.Cap.ROUND
                    ribbonPaint.color = ColorUtils.blendARGB(brightTip, 0xFFFFEDD5.toInt(), 0.55f)
                    for (i in 0 until count) {
                        val speed = 0.26 + (i % 4) * 0.07
                        val p = ((timeSec * speed + i * 0.193) % 1.0).toFloat()
                        val sx = w * (0.08f + ((i * 37) % 86) / 100f) - p * w * 0.06f
                        val sy = h * (0.14f + p * 0.78f)
                        val len = density * (14f + (i % 3) * 8f)
                        val env = sin(p * PI).toFloat().coerceIn(0f, 1f)
                        ribbonPaint.strokeWidth = density * (0.85f + (i % 2) * 0.35f)
                        ribbonPaint.alpha = (alpha * 0.30f * env).toInt().coerceIn(0, 82)
                        canvas.drawLine(sx, sy, sx - len * 0.18f, sy + len, ribbonPaint)
                    }
                }
                "sanskrit_temple.webp" -> {
                    // Slow rising golden diya embers from the lower sanctuary
                    val count = if (cachedThermalThrottled) 8 else 14
                    motePaint.style = Paint.Style.FILL
                    for (i in 0 until count) {
                        val p = ((timeSec * (0.09 + (i % 3) * 0.025) + i * 0.271) % 1.0).toFloat()
                        val env = sin(p * PI).toFloat().coerceIn(0f, 1f)
                        val sway = sin(timeSec * 1.4 + i * 1.7).toFloat() * w * 0.032f
                        val x = w * (0.24f + ((i * 29) % 52) / 100f) + sway
                        val y = h * (0.84f - p * 0.36f)
                        val r = density * (1.4f + (i % 3) * 0.75f)
                        motePaint.color = if (i % 2 == 0) 0xFFFFD54F.toInt() else 0xFFFF9800.toInt()
                        motePaint.alpha = (alpha * 0.65f * env).toInt().coerceIn(0, 175)
                        canvas.drawCircle(x, y, r, motePaint)
                    }
                }
                "sacred_grove.webp", "lotus_resonance.webp" -> {
                    // Drifting golden fireflies & soft lotus light-petals
                    val count = if (cachedThermalThrottled) 7 else 12
                    val isLotus = (worldAsset == "lotus_resonance.webp")
                    motePaint.style = Paint.Style.FILL
                    for (i in 0 until count) {
                        val p = ((timeSec * (0.065 + (i % 3) * 0.018) + i * 0.31) % 1.0).toFloat()
                        val pulse = 0.45f + 0.55f * sin(timeSec * 2.1 + i * 1.9).toFloat()
                        val env = sin(p * PI).toFloat().coerceIn(0f, 1f) * pulse
                        val x = w * (0.10f + ((i * 41) % 80) / 100f) + sin(timeSec * 0.9 + i).toFloat() * w * 0.045f
                        val y = h * (0.82f - p * 0.46f)
                        val r = density * (1.8f + (i % 3) * 0.8f)
                        motePaint.color = if (isLotus) 0xFFFBCFE8.toInt() else 0xFFFDE68A.toInt()
                        motePaint.alpha = (alpha * 0.60f * env).toInt().coerceIn(0, 165)
                        canvas.drawCircle(x, y, r, motePaint)
                    }
                }
                "cosmic_drift.webp", "aurora_skies.webp" -> {
                    // Twinkling micro-starlight + 1 graceful shooting star every ~9 seconds
                    val count = if (cachedThermalThrottled) 9 else 15
                    motePaint.style = Paint.Style.FILL
                    motePaint.color = ColorUtils.blendARGB(brightTip, Color.WHITE, 0.72f)
                    for (i in 0 until count) {
                        val twinkle = (0.25f + 0.75f * sin(timeSec * (1.3 + (i % 4) * 0.4) + i * 2.3).toFloat().coerceAtLeast(0f))
                        val x = w * (0.08f + ((i * 53) % 84) / 100f)
                        val y = h * (0.16f + ((i * 31) % 44) / 100f)
                        motePaint.alpha = (alpha * 0.52f * twinkle).toInt().coerceIn(0, 145)
                        canvas.drawCircle(x, y, density * (1.1f + (i % 2) * 0.6f), motePaint)
                    }
                    val meteorCycle = (timeSec % 9.5).toFloat()
                    if (meteorCycle < 0.95f) {
                        val mp = meteorCycle / 0.95f
                        val env = sin(mp * PI).toFloat().coerceIn(0f, 1f)
                        val mx = w * (0.18f + mp * 0.64f)
                        val my = h * (0.20f + mp * 0.16f)
                        ribbonPaint.style = Paint.Style.STROKE
                        ribbonPaint.strokeCap = Paint.Cap.ROUND
                        ribbonPaint.strokeWidth = density * 1.4f
                        ribbonPaint.color = 0xFFFFFDF8.toInt()
                        ribbonPaint.alpha = (alpha * 0.62f * env).toInt().coerceIn(0, 168)
                        canvas.drawLine(mx, my, mx - w * 0.085f, my - h * 0.022f, ribbonPaint)
                    }
                }
            }
        }

        private var cachedWorldTintColor = 0
        private var cachedWorldTintFilter: android.graphics.LightingColorFilter? = null
        private var morphedWorldTintR = 255f
        private var morphedWorldTintG = 255f
        private var morphedWorldTintB = 255f
        private var morphedWorldTintInit = false
        private var lastWorldTintMorphMs = 0L
        private var morphedInkR = 255f
        private var morphedInkG = 255f
        private var morphedInkB = 255f
        private var morphedInkInit = false
        private var lastInkMorphMs = 0L

        private fun drawGenreArtBackdrop(
            canvas: Canvas,
            state: ActiveTrackState,
            genreMood: ClassicalMood,
            timeSec: Double,
            alpha: Int,
            overrideAsset: String? = null,
            albumVibrant: Int = Color.WHITE
        ) {
            if (alpha <= 3) return
            val assetFile = overrideAsset ?: selectBackdropAsset(state, genreMood) ?: return
            val bmp = loadGenreBackdrop(assetFile) ?: return
            if (bmp.isRecycled) return

            // Subtle breathing parallax drift + PorterDuff.Mode.SCREEN fusion:
            // Pure black skies/shadows vanish seamlessly on GPU while glowing gold/lotus/aurora fuse over vibrant album colors!
            val w = width.toFloat()
            val h = height.toFloat()
            val bw = bmp.width.toFloat().coerceAtLeast(1f)
            val bh = bmp.height.toFloat().coerceAtLeast(1f)
            val swellBoost = 1.03f + calmSwell.coerceIn(0f, 1f) * 0.018f
            val baseScale = maxOf(w / bw, h / bh) * swellBoost
            val drawW = bw * baseScale
            val drawH = bh * baseScale
            val driftX = sin(timeSec * 0.16).toFloat() * w * 0.012f
            val driftY = cos(timeSec * 0.12).toFloat() * h * 0.008f
            val left = (w - drawW) * 0.5f + driftX
            val top = (h - drawH) * 0.5f + driftY
            backdropDstRect.set(left, top, left + drawW, top + drawH)

            // BeatWall v25.4 — Dynamically tint abstract silk/nebula worlds with live album-art color (zero clashing purple smoke!)
            val isAbstractWorld = (assetFile == "celestial_silk.webp" || assetFile == "neon_electric_pulse.webp" ||
                assetFile == "aurora_skies.webp" || assetFile == "cosmic_drift.webp")
            if (assetFile == "aurora_skies.webp") {
                // v25.8: Deepen OLED night sky under aurora so warm album art never creates muddy olive-brown wash
                orbPaint.shader = null
                orbPaint.color = 0xFF050811.toInt()
                orbPaint.alpha = (alpha * 0.42f).toInt().coerceIn(0, 112)
                canvas.drawRect(0f, 0f, w, h, orbPaint)
            }
            if (isAbstractWorld) {
                // BeatWall v25.6 — Liquid Track-to-Track Color Morph (~600 ms stage-lighting crossfade)
                val tintStrength = if (assetFile == "aurora_skies.webp") 0.30f else 0.56f
                val targetTint = ColorUtils.blendARGB(Color.WHITE, albumVibrant, tintStrength)
                val tr = Color.red(targetTint).toFloat()
                val tg = Color.green(targetTint).toFloat()
                val tb = Color.blue(targetTint).toFloat()
                val nowMorphMs = android.os.SystemClock.elapsedRealtime()
                if (!morphedWorldTintInit || (nowMorphMs - lastWorldTintMorphMs) > 2500L) {
                    morphedWorldTintR = tr; morphedWorldTintG = tg; morphedWorldTintB = tb
                    morphedWorldTintInit = true
                } else {
                    val dt = ((nowMorphMs - lastWorldTintMorphMs).coerceIn(1L, 120L)) / 1000f
                    val step = (1f - kotlin.math.exp((-dt / 0.20f).toDouble()).toFloat()).coerceIn(0.02f, 1f)
                    morphedWorldTintR += (tr - morphedWorldTintR) * step
                    morphedWorldTintG += (tg - morphedWorldTintG) * step
                    morphedWorldTintB += (tb - morphedWorldTintB) * step
                }
                lastWorldTintMorphMs = nowMorphMs
                val smoothTint = Color.rgb(
                    morphedWorldTintR.toInt().coerceIn(0, 255),
                    morphedWorldTintG.toInt().coerceIn(0, 255),
                    morphedWorldTintB.toInt().coerceIn(0, 255)
                )
                val qTint = (smoothTint and 0x00F0F0F0) or (0xFF shl 24)
                if (cachedWorldTintFilter == null || cachedWorldTintColor != qTint) {
                    cachedWorldTintColor = qTint
                    cachedWorldTintFilter = android.graphics.LightingColorFilter(qTint, 0x00000000)
                }
                backdropBmpPaint.colorFilter = cachedWorldTintFilter
            } else {
                backdropBmpPaint.colorFilter = null
            }
            backdropBmpPaint.xfermode = screenXfermode
            backdropBmpPaint.alpha = alpha.coerceIn(0, 255)
            canvas.drawBitmap(bmp, null, backdropDstRect, backdropBmpPaint)
            backdropBmpPaint.xfermode = null
            backdropBmpPaint.colorFilter = null
        }

        private fun drawWhisperSilkStaff(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            vibrant: Int,
            brightTip: Int,
            timeSec: Double,
            masterAlpha: Int,
            showLightBeads: Boolean = false
        ) {
            // 5 ultra-delicate translucent hairlines flowing softly beneath active lyrics (zero stamped notes/clefs)
            val spanW = width * 0.88f
            val startX = cx - spanW * 0.5f
            val steps = 44
            val lineGap = density * (if (showLightBeads) 6.4f else 5.2f)
            val swell = calmSwell.coerceIn(0.15f, 1.0f)
            val amp = width * 0.013f * (0.45f + 0.55f * swell)

            ribbonPaint.style = Paint.Style.STROKE
            ribbonPaint.strokeCap = Paint.Cap.ROUND
            ribbonPaint.strokeWidth = density * (if (showLightBeads) 0.88f else 0.72f)
            val staffCol = ColorUtils.blendARGB(vibrant, brightTip, 0.48f)

            for (lineIdx in 0 until 5) {
                ribbonPath.reset()
                val offsetIndex = lineIdx - 2f
                val baseY = cy + offsetIndex * lineGap
                val phase = lineIdx * 0.14
                for (s in 0..steps) {
                    val u = s.toFloat() / steps
                    val x = startX + u * spanW
                    val sinU = sin(u * PI).toFloat().coerceAtLeast(0f)
                    val env = sinU * sinU
                    val wave = sin(u * PI * 1.85 - timeSec * 0.42 + phase).toFloat()
                    val y = baseY + wave * amp * env
                    if (s == 0) ribbonPath.moveTo(x, y) else ribbonPath.lineTo(x, y)
                }
                val edgeDim = 1f - abs(offsetIndex) * 0.16f
                ribbonPaint.color = staffCol
                ribbonPaint.alpha = (masterAlpha * edgeDim).toInt().coerceIn(0, 255)
                canvas.drawPath(ribbonPath, ribbonPaint)
            }

            // BeatWall v23.9 — Musical Staff Poetry: 3 restrained luminous pitch light-beads gliding on the silk staff
            if (showLightBeads && masterAlpha > 10) {
                val melodyPos = beatReactor.dominantPitchNorm.coerceIn(0f, 1f)
                val beadCoreCol = ColorUtils.blendARGB(brightTip, 0xFFFFFDF8.toInt(), 0.72f)
                motePaint.style = Paint.Style.FILL
                for (b in 0 until 3) {
                    val u = ((b * 0.31f + (timeSec * 0.032).toFloat()) % 0.80f) + 0.10f
                    val bx = startX + u * spanW
                    val sinU = sin(u * PI).toFloat().coerceAtLeast(0f)
                    val env = sinU * sinU
                    val pitchLine = ((1f - melodyPos) * 4f + (b - 1) * 0.85f).coerceIn(0f, 4f)
                    val offsetIndex = pitchLine - 2f
                    val phase = pitchLine * 0.14
                    val wave = sin(u * PI * 1.85 - timeSec * 0.42 + phase).toFloat()
                    val by = cy + offsetIndex * lineGap + wave * amp * env
                    val beadA = (masterAlpha * 1.75f * env).toInt().coerceIn(0, 175)
                    if (beadA > 6) {
                        // Soft outer aura
                        motePaint.color = vibrant
                        motePaint.alpha = (beadA * 0.30f).toInt().coerceIn(0, 64)
                        canvas.drawCircle(bx, by, density * 5.2f, motePaint)
                        // Crisp luminous light-bead core
                        motePaint.color = beadCoreCol
                        motePaint.alpha = beadA
                        canvas.drawCircle(bx, by, density * 1.95f, motePaint)
                    }
                }
            }
        }

        private fun detectWavePhysicsMode(state: ActiveTrackState, genreMood: ClassicalMood): Int {
            return when {
                genreMood.style == InstrumentalStyle.INDIAN_CLASSICAL || genreMood.style == InstrumentalStyle.SANSKRIT_DEVOTIONAL -> 1
                genreMood.style == InstrumentalStyle.WESTERN_CLASSICAL -> 2
                else -> {
                    val hay = "${state.title} ${state.artist}".lowercase(java.util.Locale.US)
                    val isEdm = hay.contains("dj ") || hay.contains("edm") || hay.contains("remix") ||
                        hay.contains("trance") || hay.contains("house") || hay.contains("techno") ||
                        hay.contains("mashup") || hay.contains("club") || hay.contains("progressive") ||
                        hay.contains("electronic")
                    if (isEdm) 3 else 0
                }
            }
        }

        private fun drawUpperAuroraCurtains(
            canvas: Canvas,
            timeSec: Double,
            secondary: Int,
            accent: Int,
            masterAlpha: Int
        ) {
            // BeatWall v23.4 — Subtle Upper-Sky Aurora Curtains (Instrumental Mode Only)
            // Capped at ultra-low opacity so home screen icons remain effortlessly legible.
            val dndMult = if (deviceSense.isZenDnd) 0.45 else 1.0
            val trebleGlow = calmTreble.coerceIn(0.14f, 1.0f)
            val topY = height * 0.02f
            val botY = height * 0.46f
            val colA = ColorUtils.blendARGB(secondary, accent, 0.45f)
            val colB = ColorUtils.blendARGB(accent, Color.WHITE, 0.25f)

            auroraPaint.style = Paint.Style.FILL
            for (c in 0 until 3) {
                val baseX = width * (0.20f + c * 0.30f)
                val sway = sin(timeSec * (0.22 + c * 0.07) * dndMult + c * 2.1).toFloat() * width * (0.045f + 0.035f * trebleGlow)
                val cx = baseX + sway
                val halfW = width * (0.16f + c * 0.03f)
                val peakAlpha = (masterAlpha * (0.075f + 0.045f * trebleGlow) * (1f - c * 0.14f)).toInt().coerceIn(0, 30)
                if (peakAlpha < 3) continue
                val baseCol = if (c == 1) colB else colA
                // Quantize alpha (4-step) & RGB (16-step) so unit-space aurora shader stays cached across frames
                val qAlpha = (peakAlpha and 0xFC).coerceAtLeast(4)
                val qRgb = (baseCol and 0x00F0F0F0)
                val qKey = qRgb or (qAlpha shl 24)
                var cachedGrad: LinearGradient? = null
                for (si in auroraShaderKeys.indices) {
                    if (auroraShaderKeys[si] == qKey) {
                        cachedGrad = auroraShaders[si]
                        break
                    }
                }
                if (cachedGrad == null) {
                    val midCol = qKey
                    val edgeCol = qRgb
                    cachedGrad = LinearGradient(
                        0f, 0f, 0f, 1f,
                        intArrayOf(edgeCol, midCol, edgeCol),
                        floatArrayOf(0f, 0.42f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    auroraShaderKeys[auroraShaderCursor] = qKey
                    auroraShaders[auroraShaderCursor] = cachedGrad
                    auroraShaderCursor = (auroraShaderCursor + 1) % auroraShaderKeys.size
                }
                auroraMatrix.reset()
                auroraMatrix.setScale(1f, (botY - topY).coerceAtLeast(1f))
                auroraMatrix.postTranslate(cx, topY)
                cachedGrad.setLocalMatrix(auroraMatrix)
                auroraPaint.shader = cachedGrad
                auroraPath.reset()
                auroraPath.moveTo(cx - halfW * 0.7f, topY)
                auroraPath.quadTo(cx - halfW * 0.3f + sway * 0.4f, (topY + botY) * 0.5f, cx - halfW * 0.9f, botY)
                auroraPath.lineTo(cx + halfW * 0.9f, botY)
                auroraPath.quadTo(cx + halfW * 0.3f + sway * 0.4f, (topY + botY) * 0.5f, cx + halfW * 0.7f, topY)
                auroraPath.close()
                canvas.drawPath(auroraPath, auroraPaint)
            }
            auroraPaint.shader = null
        }

        private fun drawSereneSilkRibbons(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            vibrant: Int,
            brightTip: Int,
            timeSec: Double,
            masterAlpha: Int,
            physicsMode: Int = 0
        ) {
            // BeatWall v25.0 — Sweeping 5-Strand Luminous Additive Silk Ribbon (exact poster aesthetic!)
            val spanW = width * 1.06f
            val startX = cx - spanW * 0.5f
            val steps = if (cachedThermalThrottled) 34 else 44
            val swell = calmSwell.coerceIn(0.18f, 1.0f)
            val dndMult = if (deviceSense.isZenDnd) 0.50 else 1.0

            val speedScale = when (physicsMode) {
                1 -> 0.58 * dndMult
                2 -> 0.78 * dndMult
                3 -> 1.24 * dndMult
                else -> 0.96 * dndMult
            }
            val effectiveSwell = when (physicsMode) {
                1 -> 0.38f + 0.75f * swell
                2 -> (Math.pow(swell.toDouble(), 1.32).toFloat() * 1.45f).coerceIn(0.22f, 1.35f)
                3 -> (0.45f + 0.85f * calmBass.coerceIn(0.16f, 1.0f)).coerceIn(0.32f, 1.30f)
                else -> 0.42f + 0.68f * swell
            }

            val diagSweep = height * 0.095f
            val heroAmp = width * 0.042f
            val coreWhite = ColorUtils.blendARGB(vibrant, 0xFFFFFDF8.toInt(), 0.76f)
            val ribbonMid = ColorUtils.blendARGB(vibrant, brightTip, 0.52f)

            ribbonPaint.style = Paint.Style.STROKE
            ribbonPaint.strokeCap = Paint.Cap.ROUND
            ribbonPaint.xfermode = screenXfermode

            for (strand in 0 until 5) {
                if (cachedThermalThrottled && (strand == 1 || strand == 3)) continue
                ribbonPath.reset()
                val isHero = (strand == 2)
                val strandOffset = (strand - 2f) * density * 5.4f
                val freq = 1.65 + strand * 0.28
                val spd = (0.78 + (strand % 2) * 0.24) * speedScale * (if (strand % 2 == 0) 1.0 else -0.78)
                val phase = strand * 0.92
                val amp = heroAmp * (if (isHero) 1.0f else (0.72f + 0.12f * strand)) * effectiveSwell

                for (s in 0..steps) {
                    val u = s.toFloat() / steps
                    val x = startX + u * spanW
                    val sinU = sin(u * PI).toFloat().coerceAtLeast(0f)
                    val env = 0.22f + 0.78f * sinU
                    val diagY = (0.5f - u) * diagSweep
                    val w1 = sin(u * PI * freq - timeSec * spd + phase).toFloat()
                    val w2 = sin(u * PI * (freq * 1.65) + timeSec * (spd * 0.55) + phase * 1.4).toFloat() * 0.34f
                    val y = cy + diagY + strandOffset * env + (w1 + w2) * amp * env
                    if (s == 0) ribbonPath.moveTo(x, y) else ribbonPath.lineTo(x, y)
                }

                val baseA = (masterAlpha * (if (isHero) 0.85f else 0.44f) * (0.60f + 0.40f * swell)).toInt().coerceIn(0, 255)
                if (isHero || strand == 1 || strand == 3) {
                    ribbonPaint.color = vibrant
                    ribbonPaint.strokeWidth = density * (if (isHero) 18.0f else 10.5f)
                    ribbonPaint.alpha = (baseA * if (isHero) 0.26f else 0.14f).toInt().coerceIn(0, 88)
                    canvas.drawPath(ribbonPath, ribbonPaint)
                }
                ribbonPaint.color = ribbonMid
                ribbonPaint.strokeWidth = density * (if (isHero) 5.2f else 2.2f)
                ribbonPaint.alpha = (baseA * if (isHero) 0.58f else 0.42f).toInt().coerceIn(0, 175)
                canvas.drawPath(ribbonPath, ribbonPaint)
                ribbonPaint.color = if (isHero) coreWhite else brightTip
                ribbonPaint.strokeWidth = density * (if (isHero) 1.9f else 0.95f)
                ribbonPaint.alpha = (baseA * if (isHero) 0.94f else 0.65f).toInt().coerceIn(0, 245)
                canvas.drawPath(ribbonPath, ribbonPaint)
            }
            ribbonPaint.xfermode = null
        }

        private fun drawHeroAlbumStage(
            canvas: Canvas,
            state: ActiveTrackState,
            art: ProcessedArt?,
            lockBlend: Float,
            timeSec: Double,
            accent: Int,
            primary: Int,
            masterAlpha: Int,
            genreMood: ClassicalMood,
            isFocusMode: Boolean
        ) {
            val burnX = if (smartSenseEnabled) deviceSense.burnInShiftDpX() * density else 0f
            val burnY = if (smartSenseEnabled) deviceSense.burnInShiftDpY() * density else 0f
            val cx = width * 0.50f + burnX
            val heroCy = height * (0.315f + (0.425f - 0.315f) * lockBlend) + burnY
            val heroSize = width * (0.50f - 0.10f * lockBlend)
            val vibrant = boostLyricAccent(accent)
            val brightTip = ColorUtils.blendARGB(vibrant, Color.WHITE, 0.52f)

            // 1. Glacial, slow-breathing ambient color halo behind Hero Album Art (zero beat-bounce, zero spiky rays)
            val slowBreath = (0.5f + 0.5f * sin(timeSec * 0.55).toFloat())
            val haloR = heroSize * (0.94f + 0.08f * slowBreath + 0.06f * calmSwell)
            val haloA = (masterAlpha * (0.24f + 0.10f * slowBreath + 0.08f * calmSwell)).toInt().coerceIn(0, 255)
            backlightPaint.shader = getCachedSoftRadialShader((vibrant and 0x00FFFFFF) or (haloA shl 24))
            canvas.save()
            try {
                canvas.translate(cx, heroCy)
                canvas.scale(haloR, haloR)
                canvas.drawCircle(0f, 0f, 1f, backlightPaint)
            } finally {
                backlightPaint.shader = null
                canvas.restore()
            }

            // 2. Large Centered Floating Hero Album Art (100% still, zero bounce)
            val half = heroSize * 0.5f
            miniArtRect.set(cx - half, heroCy - half, cx + half, heroCy + half)
            val cornerR = heroSize * 0.11f

            canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(miniArtRect, cornerR, cornerR, Path.Direction.CW)
            canvas.clipPath(clipPath)
            if (art != null && state.isArtForCurrentTrack) {
                bmpPaint.alpha = masterAlpha
                canvas.drawBitmap(art.coverArt, null, miniArtRect, bmpPaint)
            } else {
                orbPaint.shader = null
                orbPaint.color = ColorUtils.blendARGB(0xFF0C1222.toInt(), primary, 0.44f)
                orbPaint.alpha = masterAlpha
                canvas.drawRect(miniArtRect, orbPaint)
                instNotePaint.textSize = heroSize * 0.34f
                instNotePaint.color = brightTip
                instNotePaint.alpha = (masterAlpha * 0.80f).toInt().coerceIn(0, 255)
                canvas.drawText("♫", cx, heroCy + heroSize * 0.11f, instNotePaint)
            }
            canvas.restore()

            rimPaint.alpha = (masterAlpha * 0.28f).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(miniArtRect, cornerR, cornerR, rimPaint)
            if (state.durationMs > 0L) {
                drawClockwiseCoverProgressRim(
                    canvas = canvas,
                    rect = miniArtRect,
                    radius = cornerR,
                    fraction = state.progressFraction(),
                    accent = accent,
                    alpha = masterAlpha,
                    isPlaying = state.isPlaying && !isLowBattery
                )
            }

            // 3. Centered Title, Artist, Sleek Precision Progress Line & Timer
            val maxTextW = width * 0.84f
            val titleY = miniArtRect.bottom + width * 0.075f
            heroTitlePaint.textSize = width * 0.056f
            heroTitlePaint.alpha = masterAlpha
            canvas.drawText(ellipsize(state.title.ifBlank { "Now Playing" }, heroTitlePaint, maxTextW), cx, titleY, heroTitlePaint)

            val artistY = titleY + heroTitlePaint.fontSpacing * 0.82f
            val displayArtist = state.artist.ifBlank {
                if (state.packageName == "com.google.android.youtube") "YouTube" else "Music"
            }
            heroArtistPaint.textSize = width * 0.038f
            heroArtistPaint.color = ColorUtils.blendARGB(accent, Color.WHITE, 0.62f)
            heroArtistPaint.alpha = (masterAlpha * 0.86f).toInt().coerceIn(0, 255)
            canvas.drawText(ellipsize(displayArtist, heroArtistPaint, maxTextW), cx, artistY, heroArtistPaint)

            val progW = width * 0.76f
            val progY = artistY + width * 0.048f
            val progFrac = if (state.durationMs > 0L) state.progressFraction() else 0f
            drawSquigglyProgressLine(
                canvas = canvas,
                startX = cx - progW * 0.5f,
                centerY = progY,
                totalW = progW,
                progressFrac = progFrac,
                ampScale = calmSwell,
                accent = accent,
                alpha = masterAlpha
            )

            val posMs = state.currentPositionMs()
            val durMs = state.durationMs
            val timeStr = if (durMs > 0L) "${formatTime(posMs)} / ${formatTime(durMs)}" else formatTime(posMs)
            studioTimerPaint.textSize = width * 0.029f
            studioTimerPaint.color = ColorUtils.blendARGB(accent, Color.WHITE, 0.45f)
            studioTimerPaint.alpha = (masterAlpha * 0.82f).toInt().coerceIn(0, 255)
            canvas.drawText(timeStr, cx, progY + width * 0.044f, studioTimerPaint)

            // 4. Serene Lower Stage (well above One UI page dots & dock)
            val isIndian = !isFocusMode && genreMood.style == InstrumentalStyle.INDIAN_CLASSICAL
            val ribbonCy = (progY + width * 0.25f).coerceAtMost(height * (0.745f - 0.045f * lockBlend))
            if (isIndian) {
                drawGlidingSwarasRow(canvas, cx, ribbonCy - width * 0.082f, vibrant, brightTip, timeSec, masterAlpha)
            }
            drawSereneSilkRibbons(canvas, cx, ribbonCy, vibrant, brightTip, timeSec, masterAlpha)
        }

        private fun nextRiseRand(): Float {
            // Fast zero-allocation xorshift32 -> [0f, 1f)
            var x = riseRngState
            x = x xor (x shl 13)
            x = x xor (x ushr 17)
            x = x xor (x shl 5)
            riseRngState = if (x == 0) 0x5A17C391 else x
            return ((riseRngState ushr 8) and 0xFFFFFF) / 16777216f
        }

        private fun stepRisingGoldenNotes(dtSec: Float, playing: Boolean) {
            val dt = dtSec.coerceIn(0.001f, 0.08f)
            var activeCount = 0
            for (i in 0 until risingNoteCount) {
                val age = riseAge[i]
                if (age >= 0f) {
                    val speedMul = if (playing) (0.90f + calmSwell * 0.25f) else 1.45f
                    val nextAge = age + (dt / riseDur[i]) * speedMul
                    if (nextAge >= 1f) {
                        riseAge[i] = -1f
                    } else {
                        riseAge[i] = nextAge
                        activeCount++
                    }
                }
            }
            if (!playing) return

            val energyBoost = (beatReactor.overall * 0.45f + beatReactor.treble * 0.40f) * beatReactor.liveMix
            riseSpawnTimer -= dt * (1.0f + energyBoost * 1.15f)
            if (riseSpawnTimer <= 0f && activeCount < risingNoteCount) {
                var slot = -1
                for (i in 0 until risingNoteCount) {
                    if (riseAge[i] < 0f) {
                        slot = i
                        break
                    }
                }
                if (slot >= 0) {
                    riseAge[slot] = 0f
                    riseDur[slot] = 5.6f + nextRiseRand() * 3.0f
                    riseStartX[slot] = 0.16f + nextRiseRand() * 0.68f
                    riseDriftX[slot] = 0.03f + nextRiseRand() * 0.14f
                    riseSwayPhase[slot] = nextRiseRand() * (PI.toFloat() * 2f)
                    riseSwayAmp[slot] = 0.022f + nextRiseRand() * 0.032f
                    riseScale[slot] = 0.64f + nextRiseRand() * 0.60f
                    riseTilt[slot] = (nextRiseRand() - 0.5f) * 24f
                    riseGlyph[slot] = (nextRiseRand() * risingNoteGlyphs.size).toInt().coerceIn(0, risingNoteGlyphs.lastIndex)
                }
                riseSpawnTimer = 0.72f + nextRiseRand() * 0.62f
            }
        }

        private fun drawRisingGoldenNotes(
            canvas: Canvas,
            originY: Float,
            vibrant: Int,
            brightTip: Int,
            timeSec: Double,
            lyricBlend: Float,
            isIndianStyle: Boolean,
            refrainLift: Float,
            masterAlpha: Int
        ) {
            // Warm golden-ivory core harmonized with live album-art highlight
            val goldGlow = ColorUtils.blendARGB(0xFFF59E0B.toInt(), vibrant, 0.26f)
            val goldCore = ColorUtils.blendARGB(0xFFFFF7D6.toInt(), brightTip, 0.22f)
            val dustTint = ColorUtils.blendARGB(0xFFFDE68A.toInt(), brightTip, 0.28f)

            // BeatWall v26.7 — Dim & margin-bias floating golden notes (~22%) during lyrics so text stays razor-clean
            val maxRisePx = height * (0.64f - 0.08f * lyricBlend)
            val modeAlphaScale = (0.90f - 0.68f * lyricBlend) * refrainLift.coerceIn(0.85f, 1.20f)
            val baseTextSize = width * 0.048f

            for (i in 0 until risingNoteCount) {
                val age = riseAge[i]
                if (age < 0f || age >= 1f) continue

                // Smooth bell envelope: soft birth (0..18%), luminous mid-glide, silky dissolve (68..100%)
                val fadeIn = (age / 0.18f).coerceIn(0f, 1f)
                val fadeOut = ((1f - age) / 0.32f).coerceIn(0f, 1f)
                val env = (fadeIn * fadeIn * (3f - 2f * fadeIn)) * (fadeOut * fadeOut * (3f - 2f * fadeOut))
                if (env < 0.01f) continue

                // Gentle decelerating upward glide + organic S-curve sway
                val riseEase = 1f - (1f - age) * (1f - age) * 0.35f
                val y = originY - maxRisePx * age * riseEase

                // On Sitar/Indian classical, bias origin slightly left-to-center; during lyrics, push gently to left/right margins
                val baseStartNorm = if (isIndianStyle) (0.14f + riseStartX[i] * 0.56f) else riseStartX[i]
                val marginNorm = if (baseStartNorm < 0.5f) {
                    0.06f + (baseStartNorm * 0.30f)
                } else {
                    0.79f + ((baseStartNorm - 0.5f) * 0.30f)
                }
                val startNorm = baseStartNorm + (marginNorm - baseStartNorm) * lyricBlend
                val sway = sin((timeSec * 1.15 + riseSwayPhase[i] + age * 4.2)).toFloat() * riseSwayAmp[i]
                val x = (width * (startNorm + riseDriftX[i] * age + sway)).coerceIn(width * 0.05f, width * 0.95f)

                val depthAlpha = 0.58f + 0.42f * ((riseScale[i] - 0.64f) / 0.60f).coerceIn(0f, 1f)
                val noteAlpha = (masterAlpha * modeAlphaScale * env * depthAlpha).toInt().coerceIn(0, 255)
                if (noteAlpha < 4) continue

                // 1. Soft golden bokeh halo behind each note (uses cached radial shader — zero GPU blur churn)
                val haloR = baseTextSize * riseScale[i] * 1.18f
                val haloA = (noteAlpha * 0.42f).toInt().coerceIn(0, 140) and 0xF0
                if (haloA > 0) {
                    orbPaint.shader = getCachedSoftRadialShader((goldGlow and 0x00FFFFFF) or (haloA shl 24))
                    canvas.save()
                    try {
                        canvas.translate(x, y - baseTextSize * riseScale[i] * 0.25f)
                        canvas.scale(haloR, haloR)
                        canvas.drawCircle(0f, 0f, 1f, orbPaint)
                    } finally {
                        orbPaint.shader = null
                        canvas.restore()
                    }
                }

                // 2. Two delicate trailing golden stardust motes around the note
                val dustA = (noteAlpha * 0.68f).toInt().coerceIn(0, 210)
                risingDustPaint.color = dustTint
                risingDustPaint.alpha = dustA
                val d1x = x - width * 0.018f * riseScale[i] + sin((timeSec * 2.1 + i)).toFloat() * density * 3f
                val d1y = y + density * (8f + 5f * age)
                canvas.drawCircle(d1x, d1y, density * (1.15f * riseScale[i]), risingDustPaint)

                risingDustPaint.alpha = (dustA * 0.62f).toInt()
                val d2x = x + width * 0.022f * riseScale[i]
                val d2y = y - density * (6f + 4f * sin((timeSec * 1.6 + i * 1.7)).toFloat())
                canvas.drawCircle(d2x, d2y, density * (0.85f * riseScale[i]), risingDustPaint)

                // 3. Delicate tilted golden-ivory musical note glyph
                val glyph = risingNoteGlyphs[riseGlyph[i]]
                val tSize = baseTextSize * riseScale[i] * (0.92f + 0.14f * fadeIn)
                val tiltDeg = riseTilt[i] + sin((timeSec * 1.3 + riseSwayPhase[i])).toFloat() * 5.5f
                canvas.save()
                try {
                    canvas.rotate(tiltDeg, x, y)
                    risingNotePaint.textSize = tSize
                    // Warm golden outer bloom pass
                    risingNotePaint.style = Paint.Style.STROKE
                    risingNotePaint.strokeWidth = density * 1.4f * riseScale[i]
                    risingNotePaint.color = goldGlow
                    risingNotePaint.alpha = (noteAlpha * 0.45f).toInt().coerceIn(0, 140)
                    canvas.drawText(glyph, x, y, risingNotePaint)

                    // Crisp luminous ivory-gold core
                    risingNotePaint.style = Paint.Style.FILL
                    risingNotePaint.color = goldCore
                    risingNotePaint.alpha = noteAlpha
                    canvas.drawText(glyph, x, y, risingNotePaint)
                } finally {
                    canvas.restore()
                }
            }
        }

        private fun drawGlidingSwarasRow(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            vibrant: Int,
            brightTip: Int,
            timeSec: Double,
            masterAlpha: Int
        ) {
            // Pure, refined typography: सा  रे  ग  म  प  ध  नि  सां
            // Continuous silky melodic glide from Sa -> Re -> Ga -> Ma -> Pa -> Dha -> Ni -> Sa (never frozen, never jumpy!)
            val spanW = width * 0.82f
            val startX = cx - spanW * 0.5f
            val stepX = spanW / 7f
            val useRoman = GalleryPreferences.getLyricScriptPref(applicationContext) == LyricScriptPref.ROMANIZED
            val labels = if (useRoman) scaleRoman else scaleDevanagari

            val wavePos = ((sin(timeSec * 0.44 - PI * 0.5) * 0.5 + 0.5) * 7.0).toFloat()
            val pitchNudge = ((beatReactor.dominantPitchNorm - 0.5f) * 1.1f * beatReactor.liveMix).coerceIn(-0.6f, 0.6f)
            val glideCursor = (wavePos + pitchNudge).coerceIn(0f, 7f)

            val auraX = startX + glideCursor * stepX
            val auraR = width * (0.068f + 0.012f * calmSwell)
            val auraA = (masterAlpha * (0.28f + 0.14f * calmSwell)).toInt().coerceIn(0, 255)
            orbPaint.shader = getCachedSoftRadialShader((vibrant and 0x00FFFFFF) or (auraA shl 24))
            canvas.save()
            try {
                canvas.translate(auraX, cy)
                canvas.scale(auraR, auraR)
                canvas.drawCircle(0f, 0f, 1f, orbPaint)
            } finally {
                orbPaint.shader = null
                canvas.restore()
            }

            val textSize = width * 0.044f
            swaraPaint.textSize = textSize
            for (i in 0 until 8) {
                val dist = abs(i - glideCursor)
                val glow = kotlin.math.exp(-(dist * dist) / 0.85f).coerceIn(0f, 1f)
                val sx = startX + i * stepX
                swaraPaint.color = ColorUtils.blendARGB(brightTip, Color.WHITE, glow * 0.94f)
                swaraPaint.alpha = (masterAlpha * (0.26f + 0.72f * glow)).toInt().coerceIn(0, 255)
                canvas.drawText(labels[i], sx, cy + textSize * 0.34f, swaraPaint)
            }
        }

        private fun drawCircularSpectrumAroundHero(
            canvas: Canvas,
            heroRect: RectF,
            cornerR: Float,
            vibrant: Int,
            brightTip: Int,
            masterAlpha: Int
        ) {
            // Trace exact rounded-square border so every ray starts at an equal 6dp gap around all sides & corners!
            coverRimPath.reset()
            coverRimPath.addRoundRect(heroRect, cornerR, cornerR, Path.Direction.CW)
            pathMeasure.setPath(coverRimPath, false)
            val totalLen = pathMeasure.length
            if (totalLen <= 0f) return

            val rayCount = 48
            val gap = density * 6.5f
            val maxRayLen = width * 0.082f * (0.35f + 0.65f * eqAmp)
            eqBarPaint.strokeCap = Paint.Cap.ROUND
            eqBarPaint.strokeWidth = density * 2.5f

            for (i in 0 until rayCount) {
                val dist = (i.toFloat() / rayCount) * totalLen
                if (!pathMeasure.getPosTan(dist, rayPos, rayTan)) continue
                // Outward normal for CW rounded-rect path is (tanY, -tanX)
                val nx = rayTan[1]
                val ny = -rayTan[0]
                val binIdx = i % 24
                val org = 0.14f + 0.46f * (0.5f + 0.5f * sin(studioPhase * 2.6 + i * 0.42).toFloat())
                val live = (0.08f + 0.92f * beatReactor.bins24[binIdx] * (1f + beatReactor.beatHit * 0.52f))
                val energy = (org + (live - org) * beatReactor.liveMix).coerceIn(0.06f, 1.32f)
                val len = density * 3f + maxRayLen * energy

                val x0 = rayPos[0] + nx * gap
                val y0 = rayPos[1] + ny * gap
                val x1 = x0 + nx * len
                val y1 = y0 + ny * len
                eqBarPaint.color = ColorUtils.blendARGB(vibrant, brightTip, (energy * 0.85f).coerceIn(0f, 1f))
                eqBarPaint.alpha = (masterAlpha * (0.32f + 0.62f * energy)).toInt().coerceIn(0, 255)
                canvas.drawLine(x0, y0, x1, y1, eqBarPaint)
            }
        }

        private fun drawMinimalBansuriIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int, alpha: Int) {
            ribbonPaint.color = color
            ribbonPaint.strokeWidth = density * 1.35f
            ribbonPaint.alpha = alpha
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(-22f)
            canvas.drawLine(-r * 1.15f, 0f, r * 1.15f, 0f, ribbonPaint)
            dotPaint.color = color
            dotPaint.alpha = alpha
            for (h in -2..2) {
                canvas.drawCircle(h * r * 0.32f, 0f, density * 1.25f, dotPaint)
            }
            canvas.restore()
        }

        private fun drawMinimalTanpuraIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int, alpha: Int) {
            ribbonPaint.color = color
            ribbonPaint.strokeWidth = density * 1.35f
            ribbonPaint.alpha = alpha
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(-28f)
            // Gourd resonator + slender neck + tuning peg crossbars
            canvas.drawCircle(-r * 0.48f, 0f, r * 0.44f, ribbonPaint)
            canvas.drawLine(-r * 0.04f, 0f, r * 1.12f, 0f, ribbonPaint)
            canvas.drawLine(r * 0.85f, -r * 0.24f, r * 0.85f, r * 0.24f, ribbonPaint)
            canvas.drawLine(r * 1.05f, -r * 0.20f, r * 1.05f, r * 0.20f, ribbonPaint)
            canvas.restore()
        }

        private fun drawMinimalTablaIcon(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int, alpha: Int) {
            ribbonPaint.color = color
            ribbonPaint.strokeWidth = density * 1.35f
            ribbonPaint.alpha = alpha
            dotPaint.color = color
            dotPaint.alpha = (alpha * 0.85f).toInt().coerceIn(0, 255)
            // Bayan (left, slightly larger) + Dayan (right, smaller) top-down minimalist circles with syahi dots
            val bx = cx - r * 0.46f
            val dx = cx + r * 0.50f
            canvas.drawCircle(bx, cy, r * 0.48f, ribbonPaint)
            canvas.drawCircle(bx + r * 0.08f, cy, r * 0.18f, dotPaint)
            canvas.drawCircle(dx, cy + r * 0.06f, r * 0.36f, ribbonPaint)
            canvas.drawCircle(dx, cy + r * 0.06f, r * 0.14f, dotPaint)
        }

        private fun drawSwaralipiStage(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            vibrant: Int,
            brightTip: Int,
            badgeLabel: String,
            trackTitle: String,
            trackArtist: String,
            masterAlpha: Int
        ) {
            // Stationary Illuminated 8-Swara Scale: सा रे ग म प ध नि सां
            // Calm, zero scrolling chaos — active swara glows bright white-gold & gently lifts!
            val spanW = width * 0.86f
            val startX = cx - spanW * 0.5f
            val stepX = spanW / 7f
            val useRoman = GalleryPreferences.getLyricScriptPref(applicationContext) == LyricScriptPref.ROMANIZED
            val labels = if (useRoman) scaleRoman else scaleDevanagari
            val stringY = cy + width * 0.056f

            // 1. Calm, slow-breathing Tanpura/Sitar string positioned cleanly BELOW the swaras
            ribbonPath.reset()
            val pluck = (stringPluckAmp * width * 0.011f + width * 0.0025f * eqAmp)
            val activeU = activeScaleIdx / 7f
            val steps = 36
            for (s in 0..steps) {
                val u = s / steps.toFloat()
                val x = startX + u * spanW
                val distFocus = kotlin.math.exp(-((u - activeU) * (u - activeU)) / 0.045f)
                val env = sin(u * PI).toFloat()
                val vib = sin(u * PI * 2.5 + studioPhase * 5.2).toFloat() * pluck * (0.28f + 0.72f * distFocus) * env
                if (s == 0) ribbonPath.moveTo(x, stringY + vib) else ribbonPath.lineTo(x, stringY + vib)
            }
            ribbonPaint.color = ColorUtils.blendARGB(vibrant, brightTip, 0.45f)
            ribbonPaint.strokeWidth = density * (1.35f + stringPluckAmp * 0.75f)
            ribbonPaint.alpha = (masterAlpha * (0.34f + 0.36f * stringPluckAmp)).toInt().coerceIn(0, 255)
            canvas.drawPath(ribbonPath, ribbonPaint)

            // 2. Stationary 8-Swara Row with liquid spotlight bloom on the currently playing swara
            for (i in 0 until 8) {
                val glow = swaraGlow[i].coerceIn(0f, 1f)
                val sx = startX + i * stepX
                // Rock-steady baseline & fixed font size — zero bouncing or popcorn jumping!
                val sy = cy

                if (glow > 0.04f) {
                    val haloR = width * (0.052f + 0.016f * glow)
                    val haloA = (masterAlpha * 0.34f * glow).toInt().coerceIn(0, 255)
                    orbPaint.shader = getCachedSoftRadialShader((vibrant and 0x00FFFFFF) or (haloA shl 24))
                    canvas.save()
                    try {
                        canvas.translate(sx, sy)
                        canvas.scale(haloR, haloR)
                        canvas.drawCircle(0f, 0f, 1f, orbPaint)
                    } finally {
                        orbPaint.shader = null
                        canvas.restore()
                    }
                }

                val textSize = width * 0.048f
                swaraPaint.textSize = textSize
                swaraPaint.color = ColorUtils.blendARGB(brightTip, Color.WHITE, glow * 0.92f)
                swaraPaint.alpha = (masterAlpha * (0.32f + 0.68f * glow)).toInt().coerceIn(0, 255)
                canvas.drawText(labels[i], sx, sy + textSize * 0.34f, swaraPaint)

                // Tiny calm pearl dot on the tanpura string directly beneath the active swara
                if (glow > 0.15f) {
                    dotPaint.color = Color.WHITE
                    dotPaint.alpha = (masterAlpha * 0.75f * glow).toInt().coerceIn(0, 255)
                    canvas.drawCircle(sx, stringY, density * (1.6f + 1.4f * glow), dotPaint)
                }
            }

            val badgeY = stringY + width * 0.072f
            val labelText = badgeLabel.ifBlank { "INDIAN CLASSICAL" }
            drawClassicalBadge(canvas, cx, badgeY, labelText, vibrant, masterAlpha)

            // Minimalist monochrome line-art emblems calmly flanking the Raga badge
            val combinedLower = (trackTitle + " " + trackArtist).lowercase(java.util.Locale.US)
            val isFlute = combinedLower.contains("flute") || combinedLower.contains("bansuri") ||
                combinedLower.contains("chaurasia") || combinedLower.contains("himalaya") ||
                combinedLower.contains("ronu")
            val badgeHalfW = (studioTimerPaint.measureText(labelText.uppercase(java.util.Locale.US)) * 0.5f)
                .coerceAtLeast(width * 0.16f)
            val iconR = width * 0.028f
            val iconY = badgeY - width * 0.010f
            val iconAlpha = (masterAlpha * 0.72f).toInt().coerceIn(0, 255)
            val tablaGlowAlpha = (masterAlpha * (0.58f + 0.38f * (beatReactor.bass * beatReactor.liveMix))).toInt().coerceIn(0, 255)
            val leftIconX = (cx - badgeHalfW - width * 0.068f).coerceAtLeast(width * 0.10f)
            val rightIconX = (cx + badgeHalfW + width * 0.068f).coerceAtMost(width * 0.90f)
            if (isFlute) {
                drawMinimalBansuriIcon(canvas, leftIconX, iconY, iconR, brightTip, iconAlpha)
            } else {
                drawMinimalTanpuraIcon(canvas, leftIconX, iconY, iconR, brightTip, iconAlpha)
            }
            drawMinimalTablaIcon(canvas, rightIconX, iconY, iconR, brightTip, tablaGlowAlpha)
        }

        private fun drawWesternStaffStage(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            vibrant: Int,
            brightTip: Int,
            badgeLabel: String,
            masterAlpha: Int
        ) {
            val spanW = width * 0.88f
            val startX = cx - spanW * 0.5f
            val lineGap = width * 0.028f
            val staffTop = cy - lineGap * 2f

            // 1. Crisp 5-line musical staff
            baselinePaint.style = Paint.Style.STROKE
            baselinePaint.color = ColorUtils.blendARGB(vibrant, Color.WHITE, 0.35f)
            baselinePaint.strokeWidth = density * 1.05f
            baselinePaint.alpha = (masterAlpha * 0.34f).toInt().coerceIn(0, 255)
            for (l in 0 until 5) {
                val ly = staffTop + l * lineGap
                canvas.drawLine(startX, ly, startX + spanW, ly, baselinePaint)
            }

            // 2. Clean Vector Treble Clef on the left edge (zero font tofu boxes!)
            val clefX = startX + width * 0.055f
            clefPath.reset()
            clefPath.moveTo(clefX + lineGap * 0.12f, staffTop + lineGap * 4.55f)
            clefPath.cubicTo(
                clefX - lineGap * 0.45f, staffTop + lineGap * 4.45f,
                clefX - lineGap * 0.10f, staffTop + lineGap * 3.75f,
                clefX + lineGap * 0.08f, staffTop + lineGap * 3.30f
            )
            clefPath.lineTo(clefX + lineGap * 0.08f, staffTop - lineGap * 0.55f)
            clefPath.cubicTo(
                clefX + lineGap * 0.78f, staffTop - lineGap * 0.10f,
                clefX + lineGap * 0.72f, staffTop + lineGap * 1.15f,
                clefX - lineGap * 0.52f, staffTop + lineGap * 2.15f
            )
            clefPath.cubicTo(
                clefX - lineGap * 0.88f, staffTop + lineGap * 3.10f,
                clefX + lineGap * 0.20f, staffTop + lineGap * 3.95f,
                clefX + lineGap * 0.65f, staffTop + lineGap * 3.15f
            )
            clefPath.cubicTo(
                clefX + lineGap * 0.90f, staffTop + lineGap * 2.40f,
                clefX + lineGap * 0.15f, staffTop + lineGap * 1.85f,
                clefX - lineGap * 0.18f, staffTop + lineGap * 2.55f
            )
            ribbonPaint.color = brightTip
            ribbonPaint.strokeWidth = density * 2.0f
            ribbonPaint.alpha = (masterAlpha * 0.78f).toInt().coerceIn(0, 255)
            canvas.drawPath(clefPath, ribbonPaint)

            // 3. Live Pitch-Tracked Vector Musical Notes gliding right-to-left across the 5 lines
            val noteAreaStart = startX + width * 0.12f
            val noteAreaW = spanW - width * 0.12f
            val rx = lineGap * 0.52f
            val ry = lineGap * 0.38f
            val stemLen = lineGap * 2.35f

            for (i in 0 until notationSlotCount) {
                val u = noteSlotX[i]
                if (u < 0f || u > 1.05f) continue
                val fade = sin(u.coerceIn(0f, 1f) * PI).toFloat().coerceIn(0f, 1f)
                val nx = noteAreaStart + u * noteAreaW
                // Quantize pitch to 9 clean staff steps (lines + spaces)
                val stepIdx = ((1f - noteSlotPitch[i]) * 8f).toInt().coerceIn(0, 8)
                val ny = staffTop + stepIdx * (lineGap * 0.5f)
                val kind = noteSlotKind[i]
                val noteCol = if (kind == 2) Color.WHITE else brightTip
                val nAlpha = (masterAlpha * fade * (if (kind == 2) 0.96f else 0.82f)).toInt().coerceIn(0, 255)

                val stemUp = stepIdx >= 4
                ribbonPaint.color = noteCol
                ribbonPaint.strokeWidth = density * 1.55f
                ribbonPaint.alpha = nAlpha
                dotPaint.color = noteCol
                dotPaint.alpha = nAlpha

                // Optional Sharp (#) or Flat (b) minimalist accidental left of notehead
                if (kind == 4) {
                    val ax = nx - rx * 2.2f
                    ribbonPaint.strokeWidth = density * 1.15f
                    canvas.drawLine(ax - rx * 0.35f, ny - ry * 1.4f, ax - rx * 0.35f, ny + ry * 1.4f, ribbonPaint)
                    canvas.drawLine(ax + rx * 0.35f, ny - ry * 1.4f, ax + rx * 0.35f, ny + ry * 1.4f, ribbonPaint)
                    canvas.drawLine(ax - rx * 0.75f, ny - ry * 0.42f, ax + rx * 0.75f, ny - ry * 0.65f, ribbonPaint)
                    canvas.drawLine(ax - rx * 0.75f, ny + ry * 0.65f, ax + rx * 0.75f, ny + ry * 0.42f, ribbonPaint)
                    ribbonPaint.strokeWidth = density * 1.55f
                } else if (kind == 5) {
                    val ax = nx - rx * 2.1f
                    ribbonPaint.strokeWidth = density * 1.2f
                    canvas.drawLine(ax - rx * 0.25f, ny - ry * 2.0f, ax - rx * 0.25f, ny + ry * 0.9f, ribbonPaint)
                    arcRect.set(ax - rx * 0.25f, ny - ry * 0.25f, ax + rx * 0.65f, ny + ry * 0.85f)
                    canvas.drawArc(arcRect, -90f, 180f, false, ribbonPaint)
                    ribbonPaint.strokeWidth = density * 1.55f
                }

                // Notehead: hollow for Whole (3) & Half (2), filled for Quarter/Beamed
                val isHollow = (kind == 2 || kind == 3)
                canvas.save()
                canvas.translate(nx, ny)
                canvas.rotate(-18f)
                arcRect.set(-rx, -ry, rx, ry)
                if (isHollow) canvas.drawOval(arcRect, ribbonPaint) else canvas.drawOval(arcRect, dotPaint)
                canvas.restore()

                if (kind == 3) {
                    // Fermata arc + dot gracefully above sustained whole note
                    arcRect.set(nx - rx * 1.45f, ny - lineGap * 1.45f, nx + rx * 1.45f, ny - lineGap * 0.35f)
                    canvas.drawArc(arcRect, 180f, 180f, false, ribbonPaint)
                    canvas.drawCircle(nx, ny - lineGap * 0.75f, density * 1.4f, dotPaint)
                } else if (kind == 1) {
                    // Beamed Eighth-Note Pair (♫)
                    val nx2 = nx + lineGap * 1.15f
                    val ny2 = (ny - lineGap * 0.45f).coerceIn(staffTop, staffTop + lineGap * 4f)
                    canvas.save()
                    canvas.translate(nx2, ny2)
                    canvas.rotate(-18f)
                    arcRect.set(-rx, -ry, rx, ry)
                    canvas.drawOval(arcRect, dotPaint)
                    canvas.restore()
                    val sx1 = if (stemUp) (nx + rx * 0.82f) else (nx - rx * 0.82f)
                    val sx2 = if (stemUp) (nx2 + rx * 0.82f) else (nx2 - rx * 0.82f)
                    val sy1 = if (stemUp) (ny - stemLen) else (ny + stemLen)
                    val sy2 = if (stemUp) (ny2 - stemLen) else (ny2 + stemLen)
                    canvas.drawLine(sx1, ny, sx1, sy1, ribbonPaint)
                    canvas.drawLine(sx2, ny2, sx2, sy2, ribbonPaint)
                    ribbonPaint.strokeWidth = density * 2.6f
                    canvas.drawLine(sx1, sy1, sx2, sy2, ribbonPaint)
                    ribbonPaint.strokeWidth = density * 1.55f
                } else {
                    // Standard stem for Quarter / Half / Accidental notes
                    val sx = if (stemUp) (nx + rx * 0.82f) else (nx - rx * 0.82f)
                    val syEnd = if (stemUp) (ny - stemLen) else (ny + stemLen)
                    canvas.drawLine(sx, ny, sx, syEnd, ribbonPaint)
                }

                if (kind == 2) {
                    baselinePaint.alpha = (masterAlpha * fade * 0.36f).toInt().coerceIn(0, 255)
                    canvas.drawLine(nx - lineGap * 1.1f, staffTop, nx - lineGap * 1.1f, staffTop + lineGap * 4f, baselinePaint)
                }
            }

            // Subtle dynamic expression marking (p / mf / f) calmly beneath the Treble Clef
            val dynLabel = when {
                beatReactor.overall * beatReactor.liveMix > 0.52f -> "f"
                beatReactor.overall * beatReactor.liveMix > 0.24f -> "mf"
                else -> "p"
            }
            studioTimerPaint.textSize = width * 0.030f
            studioTimerPaint.color = brightTip
            studioTimerPaint.alpha = (masterAlpha * 0.62f).toInt().coerceIn(0, 255)
            canvas.drawText(dynLabel, clefX, staffTop + lineGap * 5.6f, studioTimerPaint)

            if (badgeLabel.isNotBlank()) {
                drawClassicalBadge(canvas, cx, staffTop + lineGap * 5.6f, badgeLabel, vibrant, masterAlpha)
            }
        }

        private fun formatTime(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val m = totalSec / 60L
            val s = totalSec % 60L
            return String.format(java.util.Locale.US, "%02d:%02d", m, s)
        }

        private fun drawBreathingBackdrop(
            canvas: Canvas,
            bmp: android.graphics.Bitmap,
            animate: Boolean,
            timeSec: Double,
            alpha: Int,
            breathPeriodSec: Double = 14.0,
            breathAmp: Float = 0.0175f
        ) {
            val breath = if (animate) {
                1.0f + breathAmp * (1f + sin(timeSec * (2.0 * PI / breathPeriodSec)).toFloat())
            } else 1.0f
            val extraW = width * (breath - 1f) * 0.5f
            val extraH = height * (breath - 1f) * 0.5f
            backdropRect.set(-extraW, -extraH, width + extraW, height + extraH)
            bmpPaint.alpha = alpha
            canvas.drawBitmap(bmp, null, backdropRect, bmpPaint)
        }

        private fun ensureHeaderTitleLayout(title: String, maxTextW: Int): StaticLayout {
            val key = "$title|$maxTextW"
            val existing = headerTitleLayout
            if (existing != null && headerTitleCacheKey == key) return existing
            headerTitlePaint.textSize = width * 0.052f
            val built = StaticLayout.Builder.obtain(title, 0, title.length, headerTitlePaint, maxTextW)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
                .setLineSpacing(2f, 1.02f)
                .setIncludePad(false)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            headerTitleLayout = built
            headerTitleCacheKey = key
            return built
        }

        private fun drawUnifiedCompactHeader(
            canvas: Canvas,
            state: ActiveTrackState,
            art: ProcessedArt?,
            headerTop: Float,
            timeSec: Double,
            accent: Int,
            primary: Int,
            headerAlpha: Int
        ) {
            val burnX = if (smartSenseEnabled) deviceSense.burnInShiftDpX() * density else 0f
            val burnY = if (smartSenseEnabled) deviceSense.burnInShiftDpY() * density else 0f
            val leftMargin = width * 0.06f + burnX
            val rightEdge = width * 0.94f + burnX
            val thumbSize = width * 0.19f
            val headerTopShifted = headerTop + burnY

            if (art != null) {
                // Rock-solid, zero-bounce album cover
                miniArtRect.set(
                    leftMargin,
                    headerTopShifted,
                    leftMargin + thumbSize,
                    headerTopShifted + thumbSize
                )
                val backColor = (primary and 0x00FFFFFF) or (((headerAlpha * 0.36f).toInt()) shl 24)
                val backR = thumbSize * 1.15f
                backlightPaint.shader = getCachedSoftRadialShader(backColor)
                canvas.save()
                try {
                    canvas.translate(miniArtRect.centerX(), miniArtRect.centerY())
                    canvas.scale(backR, backR)
                    canvas.drawCircle(0f, 0f, 1f, backlightPaint)
                } finally {
                    backlightPaint.shader = null
                    canvas.restore()
                }

                val radius = thumbSize * 0.18f

                canvas.save()
                clipPath.reset()
                clipPath.addRoundRect(miniArtRect, radius, radius, Path.Direction.CW)
                canvas.clipPath(clipPath)
                if (state.isNotebookLm) {
                    // Live color-wheel studio emblem matching the full-screen spectrum (never stuck to a static bitmap!)
                    orbPaint.shader = null
                    orbPaint.color = ColorUtils.blendARGB(0xFF070B16.toInt(), primary, 0.28f)
                    orbPaint.alpha = headerAlpha
                    canvas.drawRect(miniArtRect, orbPaint)

                    val eR = thumbSize * 0.72f
                    orbPaint.shader = getCachedSoftRadialShader((primary and 0x00FFFFFF) or (((headerAlpha * 0.65f).toInt()) shl 24))
                    canvas.save()
                    try {
                        canvas.translate(miniArtRect.left + thumbSize * 0.30f, miniArtRect.centerY())
                        canvas.scale(eR, eR)
                        canvas.drawCircle(0f, 0f, 1f, orbPaint)
                    } finally {
                        canvas.restore()
                    }

                    orbPaint.shader = getCachedSoftRadialShader((accent and 0x00FFFFFF) or (((headerAlpha * 0.60f).toInt()) shl 24))
                    canvas.save()
                    try {
                        canvas.translate(miniArtRect.right - thumbSize * 0.28f, miniArtRect.centerY())
                        canvas.scale(eR, eR)
                        canvas.drawCircle(0f, 0f, 1f, orbPaint)
                    } finally {
                        orbPaint.shader = null
                        canvas.restore()
                    }

                    // Crisp minimalist acoustic wave icon inside the live studio badge
                    ribbonPath.reset()
                    val padX = thumbSize * 0.18f
                    val wSpan = thumbSize - padX * 2f
                    val midY = miniArtRect.centerY()
                    for (k in 0..16) {
                        val u = k / 16f
                        val ex = miniArtRect.left + padX + u * wSpan
                        val ey = midY + sin(u * PI * 3.0 + studioPhase * 1.4).toFloat() * (thumbSize * 0.14f) * sin(u * PI).toFloat()
                        if (k == 0) ribbonPath.moveTo(ex, ey) else ribbonPath.lineTo(ex, ey)
                    }
                    ribbonPaint.color = Color.WHITE
                    ribbonPaint.strokeWidth = density * 2.1f
                    ribbonPaint.alpha = (headerAlpha * 0.92f).toInt().coerceIn(0, 255)
                    canvas.drawPath(ribbonPath, ribbonPaint)
                } else if (state.isArtForCurrentTrack) {
                    bmpPaint.alpha = headerAlpha
                    canvas.drawBitmap(art.coverArt, null, miniArtRect, bmpPaint)
                } else {
                    // Soft tinted glass card with centered music-note emblem while cover art loads
                    orbPaint.shader = null
                    val fallbackBmp = art.coverArt.takeIf { !it.isRecycled }
                    if (fallbackBmp != null) {
                        bmpPaint.alpha = (headerAlpha * 0.78f).toInt().coerceIn(0, 255)
                        canvas.drawBitmap(fallbackBmp, null, miniArtRect, bmpPaint)
                    } else {
                        orbPaint.color = ColorUtils.blendARGB(0xFF0A0D16.toInt(), primary, 0.35f)
                        orbPaint.alpha = (headerAlpha * 0.85f).toInt().coerceIn(0, 255)
                        canvas.drawRect(miniArtRect, orbPaint)
                    }
                }
                canvas.restore()

                rimPaint.color = Color.WHITE
                rimPaint.strokeWidth = 1f * density
                rimPaint.alpha = (headerAlpha * 0.32f).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(miniArtRect, radius, radius, rimPaint)
            }

            val textLeft = leftMargin + thumbSize + width * 0.045f
            val maxTextW = (rightEdge - textLeft).coerceAtLeast(200f)

            val titleLayout = ensureHeaderTitleLayout(state.title, maxTextW.toInt())
            headerTitlePaint.alpha = headerAlpha
            headerArtistPaint.textSize = width * 0.036f
            headerArtistPaint.alpha = (headerAlpha * 0.80f).toInt()

            val titleH = titleLayout.height.toFloat()
            val artistH = headerArtistPaint.fontSpacing
            val eqRowOffset = thumbSize * 0.23f
            val totalBlockH = titleH + artistH * 0.92f + eqRowOffset
            val blockTop = (headerTopShifted + (thumbSize - totalBlockH) * 0.5f).coerceAtLeast(headerTopShifted - thumbSize * 0.04f)

            canvas.save()
            canvas.translate(textLeft, blockTop)
            titleLayout.draw(canvas)
            canvas.restore()

            val artistBaselineY = blockTop + titleH + artistH * 0.74f
            val displayArtist = state.artist.ifBlank {
                if (state.packageName == "com.google.android.youtube") "YouTube" else "Music"
            }
            canvas.drawText(
                ellipsize(displayArtist, headerArtistPaint, maxTextW),
                textLeft,
                artistBaselineY,
                headerArtistPaint
            )

            // Calm flowing squiggly progress line right below Artist Name (flattens smoothly on pause)
            val progFrac = if (state.durationMs > 0L) state.progressFraction() else 0f
            drawSquigglyProgressLine(
                canvas = canvas,
                startX = textLeft,
                centerY = artistBaselineY + thumbSize * 0.20f,
                totalW = maxTextW,
                progressFrac = progFrac,
                ampScale = eqAmp,
                accent = accent,
                alpha = headerAlpha
            )

            // Elapsed / Total timer + sequential bouncing ♪ ♫ ♪ ♬ notes cleanly below Album Art
            val artCenterX = leftMargin + thumbSize * 0.5f
            val subArtY = headerTop + thumbSize + width * 0.036f
            val posMs = state.currentPositionMs()
            val durMs = state.durationMs
            val timeStr = if (durMs > 0L) "${formatTime(posMs)} / ${formatTime(durMs)}" else formatTime(posMs)
            studioTimerPaint.textSize = width * 0.027f
            studioTimerPaint.color = ColorUtils.blendARGB(accent, Color.WHITE, 0.35f)
            studioTimerPaint.alpha = (headerAlpha * 0.85f).toInt().coerceIn(0, 255)
            canvas.drawText(timeStr, artCenterX, subArtY, studioTimerPaint)


        }

        private fun drawSquigglyProgressLine(
            canvas: Canvas,
            startX: Float,
            centerY: Float,
            totalW: Float,
            progressFrac: Float,
            ampScale: Float,
            accent: Int,
            alpha: Int
        ) {
            val frac = progressFrac.coerceIn(0f, 1f)
            val playedW = (totalW * frac).coerceAtLeast(0f)
            val playedEnd = startX + playedW

            // Full-width calm base rail underneath so the first 10-15s never look like a floating broken '~'
            baselinePaint.style = Paint.Style.STROKE
            baselinePaint.strokeWidth = density * 1.4f
            baselinePaint.color = ColorUtils.blendARGB(accent, Color.WHITE, 0.25f)
            baselinePaint.alpha = (alpha * 0.28f).toInt().coerceIn(0, 255)
            canvas.drawLine(startX, centerY, startX + totalW, centerY, baselinePaint)

            // Played portion: smooth, gentle Material-You squiggly wave (flattens cleanly on pause, zero jitter)
            if (playedW > 2f) {
                val smoothAmp = ampScale.coerceIn(0f, 1f)
                ribbonPaint.color = ColorUtils.blendARGB(accent, Color.WHITE, 0.36f)
                ribbonPaint.strokeWidth = density * 2.0f
                ribbonPaint.alpha = (alpha * (0.62f + 0.32f * smoothAmp)).toInt().coerceIn(0, 255)
                val amp = width * 0.0056f * smoothAmp
                val steps = (playedW / (density * 2.0f)).toInt().coerceIn(16, 160)
                ribbonPath.reset()
                for (s in 0..steps) {
                    val fx = s.toFloat() / steps
                    val x = startX + playedW * fx
                    val env = if (fx > 0.92f) ((1f - fx) / 0.08f) else 1f
                    val y = centerY + sin((x / (width * 0.0072f)) - studioPhase * 3.0).toFloat() * amp * env
                    if (s == 0) ribbonPath.moveTo(x, y) else ribbonPath.lineTo(x, y)
                }
                canvas.drawPath(ribbonPath, ribbonPaint)

                dotPaint.color = Color.WHITE
                dotPaint.alpha = (alpha * 0.94f).toInt().coerceIn(0, 255)
                canvas.drawCircle(playedEnd, centerY, density * 2.5f, dotPaint)
            }
        }

        private fun drawClockwiseCoverProgressRim(
            canvas: Canvas,
            rect: RectF,
            radius: Float,
            fraction: Float,
            accent: Int,
            alpha: Int,
            isPlaying: Boolean
        ) {
            val frac = fraction.coerceIn(0f, 1f)
            if (frac <= 0.002f) return

            val cx = rect.centerX()
            val l = rect.left
            val t = rect.top
            val r = rect.right
            val b = rect.bottom
            val cr = radius.coerceAtMost(minOf(rect.width(), rect.height()) * 0.5f)
            val d = cr * 2f

            coverRimPath.reset()
            coverRimPath.moveTo(cx, t)
            coverRimPath.lineTo(r - cr, t)
            arcRect.set(r - d, t, r, t + d)
            coverRimPath.arcTo(arcRect, -90f, 90f, false)
            coverRimPath.lineTo(r, b - cr)
            arcRect.set(r - d, b - d, r, b)
            coverRimPath.arcTo(arcRect, 0f, 90f, false)
            coverRimPath.lineTo(l + cr, b)
            arcRect.set(l, b - d, l + d, b)
            coverRimPath.arcTo(arcRect, 90f, 90f, false)
            coverRimPath.lineTo(l, t + cr)
            arcRect.set(l, t, l + d, t + d)
            coverRimPath.arcTo(arcRect, 180f, 90f, false)
            coverRimPath.close()

            pathMeasure.setPath(coverRimPath, false)
            val totalLen = pathMeasure.length
            if (totalLen <= 0f) return

            coverProgressPath.reset()
            pathMeasure.getSegment(0f, totalLen * frac, coverProgressPath, true)

            if (isPlaying) {
                // Live Tempo-Matched Cover Rim Heartbeat (pulses softly on real drum/tabla hits)
                val pulse = (beatReactor.beatHit * beatReactor.liveMix).coerceIn(0f, 1f)
                coverProgressGlowPaint.strokeWidth = density * (4.0f + 2.8f * pulse)
                coverProgressGlowPaint.color = ColorUtils.blendARGB(accent, Color.WHITE, pulse * 0.35f)
                coverProgressGlowPaint.alpha = (alpha * (0.34f + 0.38f * pulse)).toInt().coerceIn(0, 255)
                canvas.drawPath(coverProgressPath, coverProgressGlowPaint)
            }

            coverProgressPaint.color = accent
            coverProgressPaint.alpha = (alpha * if (isPlaying) 0.94f else 0.45f).toInt()
            canvas.drawPath(coverProgressPath, coverProgressPaint)
        }

        private fun smoothstep(x: Float): Float {
            val t = x.coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        private fun drawWindowedKaraokeLyrics(
            canvas: Canvas,
            state: ActiveTrackState,
            layouts: List<StaticLayout>,
            yCenters: FloatArray,
            maxLineWidths: FloatArray,
            lineStepPx: Float,
            scrollY: Float,
            centerX: Float,
            centerY: Float,
            clipTop: Float,
            clipBottom: Float,
            accentColor: Int,
            masterAlpha: Int,
            frameTimeNanos: Long,
            composition: LyricComposition = LyricComposition.DIAGONAL_FLOW,
            refrainFlags: BooleanArray = BooleanArray(0),
            isCurrentTrack: Boolean = true
        ) {
            val maxIdx = minOf(layouts.lastIndex, state.lyrics.lastIndex, yCenters.lastIndex)
            if (maxIdx < 0) return

            val posMs = effectiveLyricPosMs(state)
            val approxIdx = LrcParser.findLineIndex(state.lyrics, posMs + 90L).coerceIn(0, maxIdx)
            // Anchor the 9-line (-4..+4) window to visual scrollY so outer lines never pop in/out on timestamp ticks
            var visualCenterIdx = approxIdx
            var bestDist = Float.MAX_VALUE
            val scanLo = (approxIdx - 6).coerceAtLeast(0)
            val scanHi = (approxIdx + 6).coerceAtMost(maxIdx)
            for (k in scanLo..scanHi) {
                val d = abs(yCenters[k] - scrollY)
                if (d < bestDist) {
                    bestDist = d
                    visualCenterIdx = k
                }
            }
            val activeIsRefrain = approxIdx in refrainFlags.indices && refrainFlags[approxIdx]
            if (isCurrentTrack) {
                val targetBloom = if (activeIsRefrain && state.isPlaying) 1f else 0f
                refrainBloomSmooth += (targetBloom - refrainBloomSmooth) * 0.08f
            }
            val windowHalf = when (composition) {
                LyricComposition.MONOLITH_FOCUS -> 1
                LyricComposition.DRIFTING_WORDS -> 1
                LyricComposition.KINETIC_SPOTLIGHT -> 2
                LyricComposition.CALLIGRAPHIC_POETRY -> 2
                LyricComposition.SACRED_MANUSCRIPT -> 2
                LyricComposition.EPIC_VERSE -> 2
                LyricComposition.RAGA_SWARA_FLOW -> 2
                LyricComposition.GOLDEN_ARCHWAY_POETRY -> 2
                LyricComposition.DUET_DIALOGUE -> 3
                LyricComposition.CASCADING_STANZA -> 3
                LyricComposition.MUSICAL_STAFF_POETRY -> 3
                LyricComposition.EDITORIAL_MARGIN -> 4
                LyricComposition.SWISS_TIMECODE -> 4
                LyricComposition.GHOST_ECHO -> 2
                LyricComposition.NEON_HOLLOW -> 2
                LyricComposition.CINEMA_SUBTITLES -> 1
                LyricComposition.POSTER_STACK -> 1
                LyricComposition.WATERLINE_MIRROR -> 1
                LyricComposition.TYPEWRITER_NOTEBOOK -> 3
                LyricComposition.RIGHT_SPINE_MAGAZINE -> 4
                LyricComposition.COUPLET_PROGRESS -> 1
                LyricComposition.RIBBON_WAVE -> 2
                LyricComposition.SPLIT_CHROMA_FOIL -> 2
                LyricComposition.WORD_AIR_REVEAL -> 2
                LyricComposition.CENTER_OUT_BLOOM -> 2
                LyricComposition.SINGLE_WORD_PULSE -> 1
                LyricComposition.ARCHITECTURAL_STAIRCASE -> 3
                LyricComposition.WHISPER_ECHO_DOUBLE -> 2
                LyricComposition.BOOK_DROP_CAP -> 3
                LyricComposition.CINEMA_HORIZON_RAILS -> 1
                LyricComposition.DIAGONAL_FLOW -> 5
            }
            val start = if (composition == LyricComposition.MONOLITH_FOCUS ||
                composition == LyricComposition.CINEMA_SUBTITLES ||
                composition == LyricComposition.WATERLINE_MIRROR ||
                composition == LyricComposition.COUPLET_PROGRESS
            ) {
                visualCenterIdx.coerceAtLeast(0)
            } else {
                (visualCenterIdx - windowHalf).coerceAtLeast(0)
            }
            val end = (visualCenterIdx + windowHalf).coerceAtMost(maxIdx)
            val clipH = (clipBottom - clipTop).coerceAtLeast(1f)
            val mistZone = clipH * 0.035f
            val isPlaying = state.isPlaying && !isLowBattery

            // Composition-specific vertical breathing room (smoothly folds above Lockscreen fingerprint)
            val safeStep = lineStepPx.coerceAtLeast(1f)
            val homeDivisor = when (composition) {
                LyricComposition.MONOLITH_FOCUS -> 5.0f
                LyricComposition.DRIFTING_WORDS -> 5.0f
                LyricComposition.CALLIGRAPHIC_POETRY -> 5.2f
                LyricComposition.SACRED_MANUSCRIPT -> 5.4f
                LyricComposition.EPIC_VERSE -> 5.4f
                LyricComposition.GOLDEN_ARCHWAY_POETRY -> 5.6f
                LyricComposition.RAGA_SWARA_FLOW -> 5.8f
                LyricComposition.KINETIC_SPOTLIGHT -> 5.8f
                LyricComposition.MUSICAL_STAFF_POETRY -> 6.2f
                LyricComposition.DUET_DIALOGUE -> 6.6f
                LyricComposition.CASCADING_STANZA -> 6.8f
                LyricComposition.EDITORIAL_MARGIN -> 7.6f
                LyricComposition.SWISS_TIMECODE -> 7.6f
                LyricComposition.GHOST_ECHO -> 5.6f
                LyricComposition.NEON_HOLLOW -> 5.6f
                LyricComposition.CINEMA_SUBTITLES -> 6.8f
                LyricComposition.POSTER_STACK -> 5.0f
                LyricComposition.WATERLINE_MIRROR -> 4.6f
                LyricComposition.TYPEWRITER_NOTEBOOK -> 7.2f
                LyricComposition.RIGHT_SPINE_MAGAZINE -> 7.6f
                LyricComposition.COUPLET_PROGRESS -> 4.8f
                LyricComposition.RIBBON_WAVE -> 5.4f
                LyricComposition.SPLIT_CHROMA_FOIL -> 5.6f
                LyricComposition.WORD_AIR_REVEAL -> 5.8f
                LyricComposition.CENTER_OUT_BLOOM -> 5.4f
                LyricComposition.SINGLE_WORD_PULSE -> 4.8f
                LyricComposition.ARCHITECTURAL_STAIRCASE -> 6.8f
                LyricComposition.WHISPER_ECHO_DOUBLE -> 5.4f
                LyricComposition.BOOK_DROP_CAP -> 6.8f
                LyricComposition.CINEMA_HORIZON_RAILS -> 4.8f
                LyricComposition.DIAGONAL_FLOW -> 9.0f
            }
            val homeStep = (clipH / homeDivisor).coerceAtLeast(safeStep * 0.92f)
            val effectiveStep = homeStep + (safeStep - homeStep) * lockBlend
            val spreadRatio = (effectiveStep / safeStep).coerceIn(0.88f, 1.90f)

            // Strictly 2 shades (Option 2):
            // Shade 1 (Unsung & all outer lines): Soft Translucent Album Color (no plain white stealing brightness)
            // Shade 2 (Active sung sweep): Bright White-Hot Pastel Glow of that same album color
            BeatWallHealthSnapshot.activeLyricStyleLabel = when (composition) {
                LyricComposition.DIAGONAL_FLOW -> "Diagonal Flow"
                LyricComposition.SACRED_MANUSCRIPT -> "Sacred Manuscript"
                LyricComposition.EDITORIAL_MARGIN -> "Editorial Margin"
                LyricComposition.CASCADING_STANZA -> "Cascading Stanza"
                LyricComposition.MUSICAL_STAFF_POETRY -> "Musical Staff"
                LyricComposition.RAGA_SWARA_FLOW -> "Raga-Swara Flow"
                LyricComposition.MONOLITH_FOCUS -> "Monolith Focus"
                LyricComposition.CALLIGRAPHIC_POETRY -> "Calligraphic Poetry"
                LyricComposition.EPIC_VERSE -> "Epic Verse"
                LyricComposition.GOLDEN_ARCHWAY_POETRY -> "Golden Archway"
                LyricComposition.DRIFTING_WORDS -> "Drifting Words"
                LyricComposition.KINETIC_SPOTLIGHT -> "Kinetic Spotlight"
                LyricComposition.DUET_DIALOGUE -> "Duet Dialogue"
                LyricComposition.GHOST_ECHO -> "Ghost Echo"
                LyricComposition.SWISS_TIMECODE -> "Swiss Timecode"
                LyricComposition.NEON_HOLLOW -> "Neon Hollow"
                LyricComposition.CINEMA_SUBTITLES -> "Cinema Subtitles"
                LyricComposition.POSTER_STACK -> "Poster Stack"
                LyricComposition.WATERLINE_MIRROR -> "Waterline Mirror"
                LyricComposition.TYPEWRITER_NOTEBOOK -> "Typewriter Notebook"
                LyricComposition.RIGHT_SPINE_MAGAZINE -> "Right-Spine Magazine"
                LyricComposition.COUPLET_PROGRESS -> "Couplet Progress"
                LyricComposition.RIBBON_WAVE -> "Ribbon Wave"
                LyricComposition.SPLIT_CHROMA_FOIL -> "Split-Chroma Foil"
                LyricComposition.WORD_AIR_REVEAL -> "Word Air Reveal"
                LyricComposition.CENTER_OUT_BLOOM -> "Center-Out Bloom"
                LyricComposition.SINGLE_WORD_PULSE -> "Single-Word Pulse"
                LyricComposition.ARCHITECTURAL_STAIRCASE -> "Architectural Staircase"
                LyricComposition.WHISPER_ECHO_DOUBLE -> "Whisper-Echo Double"
                LyricComposition.BOOK_DROP_CAP -> "Illuminated Drop-Cap"
                LyricComposition.CINEMA_HORIZON_RAILS -> "Cinema Horizon Rails"
            }
            val rawVibrant = boostLyricAccent(accentColor)
            val nowInkMs = android.os.SystemClock.elapsedRealtime()
            val ir = Color.red(rawVibrant).toFloat()
            val ig = Color.green(rawVibrant).toFloat()
            val ib = Color.blue(rawVibrant).toFloat()
            if (!morphedInkInit || (nowInkMs - lastInkMorphMs) > 2500L) {
                morphedInkR = ir; morphedInkG = ig; morphedInkB = ib
                morphedInkInit = true
            } else {
                val dtInk = ((nowInkMs - lastInkMorphMs).coerceIn(1L, 120L)) / 1000f
                val stepInk = (1f - kotlin.math.exp((-dtInk / 0.20f).toDouble()).toFloat()).coerceIn(0.02f, 1f)
                morphedInkR += (ir - morphedInkR) * stepInk
                morphedInkG += (ig - morphedInkG) * stepInk
                morphedInkB += (ib - morphedInkB) * stepInk
            }
            lastInkMorphMs = nowInkMs
            val vibrantColor = Color.rgb(
                morphedInkR.toInt().coerceIn(0, 255),
                morphedInkG.toInt().coerceIn(0, 255),
                morphedInkB.toInt().coerceIn(0, 255)
            )
            // BeatWall v23.6 — Warm Ivory-White active lyric with subtle album-color halo glow
            val vocalGlow = (0.88f + beatReactor.mid * beatReactor.liveMix * 0.09f).coerceIn(0.88f, 0.97f)
            val ivoryTarget = when (composition) {
                LyricComposition.SACRED_MANUSCRIPT -> 0xFFFFE8A3.toInt()
                LyricComposition.EPIC_VERSE -> 0xFFFFF0C2.toInt()
                LyricComposition.GOLDEN_ARCHWAY_POETRY -> 0xFFFFF4D6.toInt()
                LyricComposition.RAGA_SWARA_FLOW -> 0xFFFFE6B8.toInt()
                LyricComposition.CALLIGRAPHIC_POETRY -> 0xFFFFF2CC.toInt()
                LyricComposition.KINETIC_SPOTLIGHT -> 0xFFFFF4D6.toInt()
                else -> 0xFFFFFDF8.toInt()
            }
            val sungRgb = ColorUtils.blendARGB(vibrantColor, ivoryTarget, vocalGlow) and 0x00FFFFFF
            val unsungRgb = ColorUtils.blendARGB(vibrantColor, Color.WHITE, 0.42f) and 0x00FFFFFF
            val bloomAmt = if (activeIsRefrain) refrainBloomSmooth else 0f
            val qGlowAlpha = ((masterAlpha * (0.46f + 0.14f * bloomAmt)).toInt().coerceIn(0, 156)) and 0xF0
            val activeGlowColor = (vibrantColor and 0x00FFFFFF) or (qGlowAlpha shl 24)
            val activeGlowRadius = ((width * (0.016f + 0.005f * bloomAmt)).coerceIn(8f, 26f) + 0.5f).toInt().toFloat()

            // BeatWall v26.7 — Design 3: GHOST_ECHO massive whisper-faint drifting watermark behind upright lyrics
            if (composition == LyricComposition.GHOST_ECHO && approxIdx in state.lyrics.indices && masterAlpha > 20) {
                val ghostWords = if (isCurrentTrack) {
                    if (approxIdx in lyricWords.indices) lyricWords[approxIdx] else emptyArray()
                } else {
                    if (approxIdx in prevLyricWords.indices) prevLyricWords[approxIdx] else emptyArray()
                }
                val heroWord = ghostWords.maxByOrNull { it.length }?.trim().orEmpty()
                if (heroWord.length >= 2) {
                    val watermarkText = if (Romanizer.containsIndicScript(heroWord)) heroWord else heroWord.uppercase(Locale.US)
                    ghostWatermarkPaint.typeface = if (Romanizer.containsIndicScript(heroWord)) fontDevanagariSerif else fontModernSansHeavy
                    ghostWatermarkPaint.textSize = (width * 0.23f).coerceAtMost(280f)
                    val wMeasured = ghostWatermarkPaint.measureText(watermarkText)
                    if (wMeasured > width * 0.94f && wMeasured > 1f) {
                        ghostWatermarkPaint.textSize *= (width * 0.94f / wMeasured)
                    }
                    val ghostAlpha = (masterAlpha * 0.085f).toInt().coerceIn(0, 24)
                    ghostWatermarkPaint.color = (vibrantColor and 0x00FFFFFF) or (ghostAlpha shl 24)
                    val driftX = sin((frameTimeNanos * 1e-9) * 0.38).toFloat() * width * 0.045f
                    val ghostY = centerY + ghostWatermarkPaint.textSize * 0.34f
                    canvas.drawText(watermarkText, width * 0.50f + driftX, ghostY, ghostWatermarkPaint)
                }
            }

            for (i in start..end) {
                val layout = layouts[i]
                val rawOffset = yCenters[i] - scrollY
                val lineOffset = rawOffset * spreadRatio
                val verticalShift = when (composition) {
                    LyricComposition.MONOLITH_FOCUS -> height * 0.045f * (1f - lockBlend)
                    LyricComposition.CINEMA_SUBTITLES -> height * 0.145f * (1f - lockBlend)
                    else -> 0f
                }
                val yPos = centerY + verticalShift + lineOffset - (layout.height / 2f)

                val topFade = smoothstep((yPos - clipTop) / mistZone)
                val botFade = smoothstep((clipBottom - (yPos + layout.height)) / mistZone)
                val mistFactor = minOf(topFade, botFade)
                if (mistFactor <= 0.005f) continue

                // BeatWall v23.6 — Editorial Lyric Depth Hierarchy:
                // Active line 100% illuminated focal point, previous lines recede like a soft memory (~36%), upcoming ~30%
                val stepDist = abs(rawOffset) / safeStep
                val depthFloor = when {
                    i == approxIdx -> 1.0f
                    composition == LyricComposition.MONOLITH_FOCUS -> 0.22f
                    i < approxIdx -> 0.36f
                    else -> 0.30f
                }
                val decayK = if (i < approxIdx) 0.30f else 0.34f
                val baseDistFade = if (i == approxIdx) 1.0f else (1f / (1f + decayK * stepDist * stepDist)).coerceIn(depthFloor, 0.64f)
                // BeatWall v25.6 — Vocal Anticipation Cue: softly brighten upcoming line ~360 ms before beat lands
                val distFade = if (isPlaying && i == approxIdx + 1 && i in state.lyrics.indices) {
                    val msUntil = state.lyrics[i].timeMs - posMs
                    if (msUntil in 1L..360L) {
                        val cue = smoothstep(1f - (msUntil / 360f))
                        baseDistFade + (0.78f - baseDistFade) * cue * 0.62f
                    } else baseDistFade
                } else baseDistFade
                val pausedScale = if (isPlaying) 1.0f else 0.78f
                val lineAlpha = (masterAlpha * distFade * mistFactor * pausedScale).toInt().coerceIn(0, 255)
                if (lineAlpha <= 2) continue

                val maxLw = if (i in maxLineWidths.indices) maxLineWidths[i] else 0f
                val scale: Float
                val dx: Float
                val pivotX: Float
                when (composition) {
                    LyricComposition.DIAGONAL_FLOW -> {
                        // Exact signature corner-to-corner diagonal: Bottom-Left (4%) -> Dead Center -> Top-Right (96%)
                        scale = (1.06f - 0.56f * smoothstep((stepDist / 3.8f).coerceIn(0f, 1f))).coerceIn(0.46f, 1.06f)
                        val relY = (lineOffset / (clipH * 0.44f)).coerceIn(-1f, 1f)
                        val halfScaledW = (maxLw * scale) * 0.5f
                        val layoutCenterX = centerX + layout.width * 0.5f
                        val leftEdgeDx = (width * 0.04f + halfScaledW) - layoutCenterX
                        val rightEdgeDx = (width * 0.96f - halfScaledW) - layoutCenterX
                        dx = when {
                            relY > 0f -> leftEdgeDx * smoothstep(relY)
                            relY < 0f -> rightEdgeDx * smoothstep(-relY)
                            else -> 0f
                        }
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.SACRED_MANUSCRIPT -> {
                        // Ceremonial centered couplet with generous scale contrast and delicate gold divider hairline
                        scale = (1.08f - 0.36f * smoothstep((stepDist / 2.2f).coerceIn(0f, 1f))).coerceIn(0.68f, 1.08f)
                        dx = 0f
                        pivotX = layout.width / 2f
                        if (i == approxIdx && lineAlpha > 30) {
                            val divY = yPos + layout.height + density * 14f
                            val divHalfW = width * 0.13f * (0.85f + 0.15f * calmSwell)
                            val divCx = width * 0.50f
                            ribbonPaint.style = Paint.Style.STROKE
                            ribbonPaint.strokeCap = Paint.Cap.ROUND
                            ribbonPaint.strokeWidth = density * 1.15f
                            val goldCol = ColorUtils.blendARGB(0xFFF59E0B.toInt(), Color.WHITE, 0.35f)
                            ribbonPaint.color = goldCol
                            ribbonPaint.alpha = (lineAlpha * 0.46f).toInt().coerceIn(0, 136)
                            canvas.drawLine(divCx - divHalfW, divY, divCx + divHalfW, divY, ribbonPaint)
                            // Tiny luminous golden midpoint jewel on the ceremonial divider
                            motePaint.style = Paint.Style.FILL
                            motePaint.color = 0xFFF59E0B.toInt()
                            motePaint.alpha = (lineAlpha * 0.30f).toInt().coerceIn(0, 82)
                            canvas.drawCircle(divCx, divY, density * 3.4f, motePaint)
                            motePaint.color = 0xFFFFF8E1.toInt()
                            motePaint.alpha = (lineAlpha * 0.85f).toInt().coerceIn(0, 220)
                            canvas.drawCircle(divCx, divY, density * 1.35f, motePaint)
                        }
                    }
                    LyricComposition.EDITORIAL_MARGIN -> {
                        // Swiss / Magazine flush-left poetry column with luminous vertical active-line tracker bar
                        scale = (1.03f - 0.24f * smoothstep((stepDist / 3.2f).coerceIn(0f, 1f))).coerceIn(0.78f, 1.03f)
                        val marginLeft = width * 0.115f
                        dx = marginLeft - centerX
                        pivotX = 0f
                        if (i == approxIdx && lineAlpha > 24) {
                            val barX = width * 0.074f
                            val barTop = yPos + density * 4f
                            val barBot = yPos + layout.height - density * 4f
                            if (barBot > barTop) {
                                ribbonPaint.style = Paint.Style.STROKE
                                ribbonPaint.strokeCap = Paint.Cap.ROUND
                                // Soft glow behind vertical tracker bar
                                ribbonPaint.color = vibrantColor
                                ribbonPaint.strokeWidth = density * 5.0f
                                ribbonPaint.alpha = (lineAlpha * 0.24f).toInt().coerceIn(0, 72)
                                canvas.drawLine(barX, barTop, barX, barBot, ribbonPaint)
                                // Crisp luminous core tracker bar
                                ribbonPaint.color = ColorUtils.blendARGB(vibrantColor, 0xFFFFFDF8.toInt(), 0.55f)
                                ribbonPaint.strokeWidth = density * 2.1f
                                ribbonPaint.alpha = (lineAlpha * 0.88f).toInt().coerceIn(0, 235)
                                canvas.drawLine(barX, barTop, barX, barBot, ribbonPaint)
                            }
                        }
                    }
                    LyricComposition.CASCADING_STANZA -> {
                        // Poetic staggered stanza gently gliding toward center as each line becomes active
                        scale = (1.06f - 0.34f * smoothstep((stepDist / 2.8f).coerceIn(0f, 1f))).coerceIn(0.70f, 1.06f)
                        val patternShift = when (i % 4) {
                            0 -> -width * 0.055f
                            1 -> width * 0.048f
                            2 -> -width * 0.032f
                            else -> width * 0.058f
                        }
                        // Settle smoothly toward center when active, stagger gently when approaching/receding
                        val settleFactor = smoothstep((stepDist / 1.4f).coerceIn(0f, 1f))
                        val maxSafeShift = ((width * 0.90f - maxLw * scale) * 0.42f).coerceAtLeast(0f)
                        dx = (patternShift * settleFactor).coerceIn(-maxSafeShift, maxSafeShift)
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.MUSICAL_STAFF_POETRY -> {
                        // Graceful centered poetic phrase resting over the 5-hairline silk staff & pitch light-beads
                        scale = (1.06f - 0.34f * smoothstep((stepDist / 2.5f).coerceIn(0f, 1f))).coerceIn(0.68f, 1.06f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.RAGA_SWARA_FLOW -> {
                        // Serene Indian classical vocal verse floating gently above gliding swara light-points
                        scale = (1.07f - 0.34f * smoothstep((stepDist / 2.3f).coerceIn(0f, 1f))).coerceIn(0.68f, 1.07f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.MONOLITH_FOCUS -> {
                        // Design 2: Cinema Monolith — massive crisp active hero line + 1 whisper-faint preview line
                        scale = (1.14f - 0.44f * smoothstep((stepDist / 1.6f).coerceIn(0f, 1f))).coerceIn(0.68f, 1.14f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.GHOST_ECHO -> {
                        // Design 3: Ghost Echo — crisp upright foreground floating over massive drifting watermark
                        scale = (1.06f - 0.34f * smoothstep((stepDist / 2.2f).coerceIn(0f, 1f))).coerceIn(0.70f, 1.06f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.SWISS_TIMECODE -> {
                        // Design 4: Swiss Timecode — flush-left upright sans + monospace 2-digit index in left gutter + hairline
                        scale = (1.03f - 0.22f * smoothstep((stepDist / 3.2f).coerceIn(0f, 1f))).coerceIn(0.80f, 1.03f)
                        val marginLeft = width * 0.168f
                        dx = marginLeft - centerX
                        pivotX = 0f
                        if (lineAlpha > 14) {
                            val gutterX = width * 0.064f
                            timecodeGutterPaint.textSize = (density * 11.5f).coerceIn(22f, 38f)
                            val idxLabel = "%02d".format((i + 1).coerceAtMost(99))
                            val gutterAlpha = if (i == approxIdx) (lineAlpha * 0.92f).toInt().coerceIn(0, 235) else (lineAlpha * 0.42f).toInt().coerceIn(0, 110)
                            timecodeGutterPaint.color = if (i == approxIdx) {
                                (vibrantColor and 0x00FFFFFF) or (gutterAlpha shl 24)
                            } else {
                                (unsungRgb and 0x00FFFFFF) or (gutterAlpha shl 24)
                            }
                            val baselineY = yPos + layout.getLineBaseline(0).toFloat()
                            canvas.drawText(idxLabel, gutterX, baselineY, timecodeGutterPaint)
                        }
                        if (i == approxIdx && lineAlpha > 24) {
                            val ruleY = yPos + layout.height + density * 9f
                            ribbonPaint.style = Paint.Style.STROKE
                            ribbonPaint.strokeCap = Paint.Cap.ROUND
                            ribbonPaint.strokeWidth = density * 1.1f
                            ribbonPaint.color = ColorUtils.blendARGB(vibrantColor, 0xFFFFFDF8.toInt(), 0.45f)
                            ribbonPaint.alpha = (lineAlpha * 0.55f).toInt().coerceIn(0, 150)
                            canvas.drawLine(width * 0.168f, ruleY, width * 0.88f, ruleY, ribbonPaint)
                        }
                    }
                    LyricComposition.GOLDEN_ARCHWAY_POETRY -> {
                        // Grand centered verse framed above a golden architectural arch backdrop
                        scale = (1.07f - 0.34f * smoothstep((stepDist / 2.4f).coerceIn(0f, 1f))).coerceIn(0.68f, 1.07f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.EPIC_VERSE -> {
                        // Monumental golden Sanskrit verse with luminous Trishul emblem at lower-right (Shiv Tandav style)
                        scale = (1.09f - 0.36f * smoothstep((stepDist / 2.2f).coerceIn(0f, 1f))).coerceIn(0.70f, 1.09f)
                        dx = 0f
                        pivotX = layout.width / 2f
                        if (i == approxIdx && lineAlpha > 30) {
                            val tx = width * 0.86f
                            val ty = height * 0.72f
                            val th = width * 0.14f
                            ribbonPaint.style = Paint.Style.STROKE
                            ribbonPaint.strokeCap = Paint.Cap.ROUND
                            ribbonPaint.xfermode = screenXfermode
                            ribbonPaint.color = 0xFFF59E0B.toInt()
                            ribbonPaint.strokeWidth = density * 5.2f
                            ribbonPaint.alpha = (lineAlpha * 0.28f).toInt().coerceIn(0, 88)
                            canvas.drawLine(tx, ty - th * 0.65f, tx, ty + th * 0.55f, ribbonPaint)
                            ribbonPaint.color = 0xFFFFE082.toInt()
                            ribbonPaint.strokeWidth = density * 2.0f
                            ribbonPaint.alpha = (lineAlpha * 0.85f).toInt().coerceIn(0, 225)
                            canvas.drawLine(tx, ty - th * 0.65f, tx, ty + th * 0.55f, ribbonPaint)
                            ribbonPath.reset()
                            ribbonPath.moveTo(tx - th * 0.26f, ty - th * 0.42f)
                            ribbonPath.quadTo(tx - th * 0.24f, ty - th * 0.10f, tx, ty - th * 0.08f)
                            ribbonPath.quadTo(tx + th * 0.24f, ty - th * 0.10f, tx + th * 0.26f, ty - th * 0.42f)
                            canvas.drawPath(ribbonPath, ribbonPaint)
                            ribbonPaint.xfermode = null
                        }
                    }
                    LyricComposition.CALLIGRAPHIC_POETRY -> {
                        // Flowing script calligraphy gently angled upward (The Night We Met style)
                        scale = (1.10f - 0.38f * smoothstep((stepDist / 2.1f).coerceIn(0f, 1f))).coerceIn(0.68f, 1.10f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.DRIFTING_WORDS -> {
                        // Cascading word-by-word diagonal poetry ("they / let / him / go / without / an / anchor")
                        scale = (1.04f - 0.36f * smoothstep((stepDist / 2.0f).coerceIn(0f, 1f))).coerceIn(0.66f, 1.04f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.KINETIC_SPOTLIGHT -> {
                        // Hero-word golden spotlight on the active line ("Tum SE HI din hota hai")
                        scale = (1.07f - 0.34f * smoothstep((stepDist / 2.3f).coerceIn(0f, 1f))).coerceIn(0.68f, 1.07f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.DUET_DIALOGUE -> {
                        // Design 5: Duet Split — clear alternating left (ice-cyan) & right (rose-gold) call-and-response
                        scale = (1.05f - 0.30f * smoothstep((stepDist / 2.6f).coerceIn(0f, 1f))).coerceIn(0.72f, 1.05f)
                        val duetShift = if (i % 2 == 0) -width * 0.125f else width * 0.125f
                        val maxSafeShift = ((width * 0.92f - maxLw * scale) * 0.48f).coerceAtLeast(width * 0.06f)
                        dx = duetShift.coerceIn(-maxSafeShift, maxSafeShift)
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.NEON_HOLLOW -> {
                        // Design 9: Neon Hollow-to-Fill — bold centered beat-reactive typography
                        val beatKick = if (i == approxIdx && isPlaying) (beatReactor.bass * beatReactor.liveMix * 0.045f) else 0f
                        scale = (1.06f + beatKick - 0.32f * smoothstep((stepDist / 2.2f).coerceIn(0f, 1f))).coerceIn(0.72f, 1.12f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.CINEMA_SUBTITLES -> {
                        // Design 10: Cinema Subtitles — clean widescreen lower-third framing
                        scale = (1.00f - 0.18f * smoothstep((stepDist / 1.8f).coerceIn(0f, 1f))).coerceIn(0.82f, 1.00f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.POSTER_STACK -> {
                        // Design 11: Poster Kinetic Stack — editorial magazine poster hero
                        scale = (1.04f - 0.36f * smoothstep((stepDist / 1.8f).coerceIn(0f, 1f))).coerceIn(0.68f, 1.04f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.WATERLINE_MIRROR -> {
                        // Design 12: Waterline Mirror — sharp serif above whisper-thin shimmering horizon
                        scale = (1.06f - 0.38f * smoothstep((stepDist / 1.8f).coerceIn(0f, 1f))).coerceIn(0.68f, 1.06f)
                        dx = 0f
                        pivotX = layout.width / 2f
                        if (i == approxIdx && lineAlpha > 24) {
                            val horizonY = yPos + layout.height + density * 7f
                            val halfW = (maxLw * 0.54f).coerceIn(width * 0.18f, width * 0.42f)
                            ribbonPaint.style = Paint.Style.STROKE
                            ribbonPaint.strokeCap = Paint.Cap.ROUND
                            ribbonPaint.strokeWidth = density * 0.9f
                            ribbonPaint.color = ColorUtils.blendARGB(vibrantColor, Color.WHITE, 0.55f)
                            ribbonPaint.alpha = (lineAlpha * 0.36f).toInt().coerceIn(0, 96)
                            canvas.drawLine(width * 0.5f - halfW, horizonY, width * 0.5f + halfW, horizonY, ribbonPaint)
                        }
                    }
                    LyricComposition.TYPEWRITER_NOTEBOOK -> {
                        // Design 13: Typewriter Notebook — flush-left monospace lyricist margin
                        scale = (1.02f - 0.20f * smoothstep((stepDist / 3.0f).coerceIn(0f, 1f))).coerceIn(0.80f, 1.02f)
                        val marginLeft = width * 0.105f
                        dx = marginLeft - centerX
                        pivotX = 0f
                    }
                    LyricComposition.RIGHT_SPINE_MAGAZINE -> {
                        // Design 14: Right-Spine Magazine — flush-right editorial column with live % progress spine
                        scale = (1.03f - 0.24f * smoothstep((stepDist / 3.2f).coerceIn(0f, 1f))).coerceIn(0.78f, 1.03f)
                        val rightAnchor = width * 0.865f
                        dx = (rightAnchor - layout.width) - centerX
                        pivotX = layout.width.toFloat()
                        if (i == approxIdx && lineAlpha > 20) {
                            val spineX = width * 0.905f
                            val barTop = yPos + density * 4f
                            val barBot = yPos + layout.height - density * 4f
                            if (barBot > barTop) {
                                ribbonPaint.style = Paint.Style.STROKE
                                ribbonPaint.strokeCap = Paint.Cap.ROUND
                                ribbonPaint.color = ColorUtils.blendARGB(vibrantColor, 0xFFFFFDF8.toInt(), 0.50f)
                                ribbonPaint.strokeWidth = density * 1.8f
                                ribbonPaint.alpha = (lineAlpha * 0.82f).toInt().coerceIn(0, 220)
                                canvas.drawLine(spineX, barTop, spineX, barBot, ribbonPaint)
                            }
                            val pct = if (state.durationMs > 1000L) {
                                ((posMs * 100L) / state.durationMs).toInt().coerceIn(0, 99)
                            } else {
                                ((approxIdx * 100) / maxIdx.coerceAtLeast(1)).coerceIn(0, 99)
                            }
                            timecodeGutterPaint.textSize = (density * 10.5f).coerceIn(20f, 34f)
                            timecodeGutterPaint.color = (vibrantColor and 0x00FFFFFF) or (((lineAlpha * 0.85f).toInt().coerceIn(0, 215)) shl 24)
                            canvas.drawText("%02d%%".format(pct), width * 0.916f, yPos + layout.getLineBaseline(0).toFloat(), timecodeGutterPaint)
                        }
                    }
                    LyricComposition.COUPLET_PROGRESS -> {
                        // Design 15: Couplet + Vocal Progress Bar — tight 2-line poetic couplet with live hairline
                        scale = (1.06f - 0.26f * smoothstep((stepDist / 1.6f).coerceIn(0f, 1f))).coerceIn(0.78f, 1.06f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.RIBBON_WAVE -> {
                        // Design 16: Floating Ribbon Wave — gentle breathing sine-wave words
                        scale = (1.05f - 0.34f * smoothstep((stepDist / 2.2f).coerceIn(0f, 1f))).coerceIn(0.70f, 1.05f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.SPLIT_CHROMA_FOIL -> {
                        // Design 17: Split-Chroma Foil — luxury vertical duotone metallic gradient
                        scale = (1.08f - 0.36f * smoothstep((stepDist / 2.2f).coerceIn(0f, 1f))).coerceIn(0.70f, 1.08f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.WORD_AIR_REVEAL -> {
                        // Design 18: Word-by-Word Air Reveal — words rise & fade live in mid-air
                        scale = (1.06f - 0.34f * smoothstep((stepDist / 2.2f).coerceIn(0f, 1f))).coerceIn(0.70f, 1.06f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.CENTER_OUT_BLOOM -> {
                        // Design 19: Center-Out Stage Bloom — symmetrical illumination from dead center
                        scale = (1.07f - 0.36f * smoothstep((stepDist / 2.2f).coerceIn(0f, 1f))).coerceIn(0.68f, 1.07f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.SINGLE_WORD_PULSE -> {
                        // Design 20: Single-Word Concert Pulse — huge isolated active word
                        scale = (1.06f - 0.42f * smoothstep((stepDist / 1.6f).coerceIn(0f, 1f))).coerceIn(0.64f, 1.06f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.ARCHITECTURAL_STAIRCASE -> {
                        // Design 21: Architectural Staircase — clean 4-column stepping cascade
                        scale = (1.03f - 0.22f * smoothstep((stepDist / 3.0f).coerceIn(0f, 1f))).coerceIn(0.80f, 1.03f)
                        val stepCol = when (i % 4) {
                            0 -> 0.085f
                            1 -> 0.145f
                            2 -> 0.205f
                            else -> 0.265f
                        }
                        val safeLeft = (width * stepCol).coerceAtMost((width * 0.94f - maxLw * scale).coerceAtLeast(width * 0.07f))
                        dx = safeLeft - centerX
                        pivotX = 0f
                        if (i == approxIdx && lineAlpha > 20) {
                            val tickY = yPos + layout.height * 0.5f
                            ribbonPaint.style = Paint.Style.STROKE
                            ribbonPaint.strokeCap = Paint.Cap.ROUND
                            ribbonPaint.strokeWidth = density * 1.4f
                            ribbonPaint.color = vibrantColor
                            ribbonPaint.alpha = (lineAlpha * 0.78f).toInt().coerceIn(0, 210)
                            val tickStart = (safeLeft - width * 0.055f).coerceAtLeast(width * 0.04f)
                            canvas.drawLine(tickStart, tickY, safeLeft - density * 8f, tickY, ribbonPaint)
                        }
                    }
                    LyricComposition.WHISPER_ECHO_DOUBLE -> {
                        // Design 22: Whisper-Echo Double Vision — ultra-thin serif/sans with offset bass-reactive echo
                        scale = (1.06f - 0.34f * smoothstep((stepDist / 2.2f).coerceIn(0f, 1f))).coerceIn(0.70f, 1.06f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                    LyricComposition.BOOK_DROP_CAP -> {
                        // Design 23: Illuminated Book Drop-Cap — flush-left literary serif with golden Drop-Cap gutter
                        scale = (1.04f - 0.24f * smoothstep((stepDist / 3.0f).coerceIn(0f, 1f))).coerceIn(0.78f, 1.04f)
                        val marginLeft = width * 0.185f
                        dx = marginLeft - centerX
                        pivotX = 0f
                        if (i == approxIdx && lineAlpha > 24 && i in state.lyrics.indices) {
                            val rawTxt = state.lyrics[i].text.trim()
                            if (rawTxt.isNotEmpty()) {
                                val firstCh = rawTxt[0]
                                if (!Romanizer.containsIndicScript(rawTxt) && firstCh.isLetter()) {
                                    // BeatWall v27.1 — Subtle 28% gilded watermark monogram + crisp golden chapter ornament (no visual doubling)
                                    dropCapPaint.typeface = fontClassicalSerif
                                    dropCapPaint.textSize = (layout.paint.textSize * 1.48f).coerceAtMost(width * 0.14f)
                                    dropCapPaint.color = (0x00FFD56B) or (((lineAlpha * 0.28f).toInt().coerceIn(0, 74)) shl 24)
                                    val capBaseY = yPos + layout.getLineBaseline(0).toFloat() + density * 4f
                                    canvas.drawText(firstCh.uppercaseChar().toString(), width * 0.056f, capBaseY, dropCapPaint)
                                    ribbonPaint.style = Paint.Style.STROKE
                                    ribbonPaint.strokeCap = Paint.Cap.ROUND
                                    ribbonPaint.strokeWidth = density * 1.35f
                                    ribbonPaint.color = 0xFFFFD56B.toInt()
                                    ribbonPaint.alpha = (lineAlpha * 0.68f).toInt().coerceIn(0, 178)
                                    val ornamentX = width * 0.152f
                                    canvas.drawLine(ornamentX, yPos + density * 3f, ornamentX, yPos + layout.height - density * 3f, ribbonPaint)
                                } else {
                                    // Clean golden illuminated manuscript jewel for Devanagari/Odia
                                    motePaint.style = Paint.Style.FILL
                                    motePaint.color = 0xFFF59E0B.toInt()
                                    motePaint.alpha = (lineAlpha * 0.85f).toInt().coerceIn(0, 225)
                                    canvas.drawCircle(width * 0.115f, yPos + layout.height * 0.48f, density * 4.2f, motePaint)
                                }
                            }
                        }
                    }
                    LyricComposition.CINEMA_HORIZON_RAILS -> {
                        // Design 24: Cinema Horizon Rails — top & bottom horizontal framing rails (zero box sides)
                        scale = (1.05f - 0.34f * smoothstep((stepDist / 1.8f).coerceIn(0f, 1f))).coerceIn(0.70f, 1.05f)
                        dx = 0f
                        pivotX = layout.width / 2f
                    }
                }

                // Subtle Refrain Bloom: gently elevate active refrain/mukhda scale (+4.5%) with zero jarring jump
                val finalScale = if (i == approxIdx && activeIsRefrain) {
                    scale * (1f + 0.045f * refrainBloomSmooth)
                } else scale

                // BeatWall v26.7 — Crisp 0-degree upright editorial typography across all 8 showcase designs
                val tiltDeg = when (composition) {
                    LyricComposition.DIAGONAL_FLOW -> -4.2f
                    LyricComposition.CALLIGRAPHIC_POETRY -> -3.5f
                    else -> 0f
                }

                canvas.save()
                canvas.translate(centerX + dx, yPos)
                if (tiltDeg != 0f) {
                    canvas.rotate(tiltDeg * (1f - lockBlend * 0.5f), pivotX, layout.height / 2f)
                }
                canvas.scale(finalScale, finalScale, pivotX, layout.height / 2f)

                if (state.lyrics[i].isInterlude) {
                    // BeatWall v25.0 — Clean vocal-gap silence: let rising golden musical notes & sweeping silk ribbon shine!
                    canvas.restore()
                    continue
                } else {
                    val lineStart = state.lyrics[i].timeMs
                    val nextStart = if (i + 1 < state.lyrics.size) state.lyrics[i + 1].timeMs else lineStart + 3500L
                    val charLen = state.lyrics[i].text.trim().length
                    val maxVocalMs = (charLen * 82L + 420L).coerceIn(1200L, 6200L)
                    val lineDur = minOf(((nextStart - lineStart) * 92L) / 100L, maxVocalMs).coerceAtLeast(650L)
                    val totalSweepFrac = when {
                        i < approxIdx -> 1.0f
                        i == approxIdx -> LrcParser.computeSweepFraction(state.lyrics[i], posMs, lineDur)
                        else -> 0.0f
                    }

                    // BeatWall v25.1 — Voice-Aware Duet Duality (Luminous Cyan-Ice <-> Warm Rose-Gold)
                    val lineSungRgb: Int = if (composition == LyricComposition.DUET_DIALOGUE) {
                        if (i % 2 == 0) 0x00E0F2FE else 0x00FCE7F3
                    } else sungRgb
                    val lineUnsungRgb: Int = if (composition == LyricComposition.DUET_DIALOGUE) {
                        if (i % 2 == 0) 0x007DD3FC else 0x00F9A8D4
                    } else unsungRgb
                    val lineGlowCol = if (composition == LyricComposition.DUET_DIALOGUE) {
                        val baseVoice = if (i % 2 == 0) 0x0038BDF8 else 0x00F472B6
                        baseVoice or (qGlowAlpha shl 24)
                    } else activeGlowColor

                    val sungTint = lineSungRgb or (lineAlpha shl 24)
                    val unsungTint = lineUnsungRgb or (((lineAlpha * 0.84f).toInt().coerceIn(0, 255)) shl 24)
                    val releaseFade = if (i == approxIdx - 1) {
                        val nextLineMs = state.lyrics[approxIdx].timeMs
                        (1f - ((posMs - nextLineMs).coerceAtLeast(0L) / 620f)).coerceIn(0f, 1f)
                    } else 0f
                    // BeatWall v25.2 — Fast GPU Stroke Halo (zero per-frame Skia Gaussian blur!) + Vibrant Two-Tone Chorus Ink
                    layout.paint.clearShadowLayer()
                    val useActiveGlow = (i == approxIdx && !isLowBattery && !cachedThermalThrottled && lineAlpha > 40)
                    val strokeGlowCol = (lineGlowCol and 0x00FFFFFF) or (((lineAlpha * 0.34f).toInt().coerceIn(0, 96)) shl 24)
                    val isVibrantInkLine = (i == approxIdx && (activeIsRefrain || composition == LyricComposition.CALLIGRAPHIC_POETRY))
                    val inkEndRgb = if (isVibrantInkLine) {
                        ColorUtils.blendARGB(vibrantColor, 0xFFFFD56B.toInt(), 0.52f) and 0x00FFFFFF
                    } else lineSungRgb
                    val chorusInkTint = inkEndRgb or (lineAlpha shl 24)

                    val preSplitWords = if (isCurrentTrack) {
                        if (i in lyricWords.indices) lyricWords[i] else emptyArray()
                    } else {
                        if (i in prevLyricWords.indices) prevLyricWords[i] else emptyArray()
                    }
                    val wordsForDrift = if (composition == LyricComposition.DRIFTING_WORDS && i == approxIdx && lineAlpha > 20) {
                        preSplitWords
                    } else emptyArray()

                    if (wordsForDrift.size in 2..9) {
                        // BeatWall v25.8 — Compact Horizontal-Wave Drifting Words (1-2 balanced rows, zero line collisions!)
                        val wordCount = wordsForDrift.size
                        val wordPaint = layout.paint
                        wordPaint.shader = null
                        wordPaint.style = Paint.Style.FILL
                        val prevAlign = wordPaint.textAlign
                        wordPaint.textAlign = Paint.Align.CENTER
                        val rowSplit = if (wordCount <= 4) wordCount else (wordCount + 1) / 2
                        val numRows = if (wordCount <= 4) 1 else 2
                        val rowGapY = wordPaint.textSize * 1.28f
                        val blockMidY = layout.height * 0.5f + wordPaint.textSize * 0.32f
                        val firstRowY = blockMidY - (if (numRows == 2) rowGapY * 0.5f else 0f)
                        val spaceW = wordPaint.measureText("  ")
                        val waveY = driftWaveYBuf
                        val waveAng = driftWaveAngBuf
                        for (rowIdx in 0 until numRows) {
                            val rStart = if (rowIdx == 0) 0 else rowSplit
                            val rEnd = if (rowIdx == 0) rowSplit else wordCount
                            var rowW = 0f
                            for (k in rStart until rEnd) {
                                rowW += wordPaint.measureText(wordsForDrift[k])
                                if (k > rStart) rowW += spaceW
                            }
                            val maxRowW = layout.width * 0.94f
                            val rowScale = if (rowW > maxRowW && rowW > 1f) (maxRowW / rowW) else 1f
                            var curX = (layout.width - rowW * rowScale) * 0.5f
                            val rowBaseY = firstRowY + rowIdx * rowGapY
                            for (wIdx in rStart until rEnd) {
                                val wTxt = wordsForDrift[wIdx]
                                val wW = wordPaint.measureText(wTxt) * rowScale
                                val wx = curX + wW * 0.5f
                                val wy = rowBaseY + wordPaint.textSize * waveY[wIdx % waveY.size]
                                val ang = waveAng[wIdx % waveAng.size] * (1f - lockBlend * 0.5f)
                                val wordFrac = (wIdx + 0.5f) / wordCount.toFloat()
                                val isLit = totalSweepFrac >= wordFrac - 0.08f
                                wordPaint.color = if (isLit) sungTint else unsungTint
                                canvas.save()
                                canvas.translate(wx, wy)
                                canvas.rotate(ang)
                                if (rowScale < 0.99f) canvas.scale(rowScale, rowScale)
                                canvas.drawText(wTxt, 0f, 0f, wordPaint)
                                canvas.restore()
                                curX += wW + spaceW * rowScale
                            }
                        }
                        wordPaint.textAlign = prevAlign
                    } else if (composition == LyricComposition.SPLIT_CHROMA_FOIL && i == approxIdx && lineAlpha > 20) {
                        // Design 17: SPLIT_CHROMA_FOIL — luxury warm-ivory top melting into vibrant accent bottom (zero-alloc fade via paint.alpha)
                        val foilTop = 0xFFFFFDF8.toInt()
                        val foilBot = (vibrantColor and 0x00FFFFFF) or (0xFF shl 24)
                        layout.paint.style = Paint.Style.FILL
                        layout.paint.shader = getCachedVerticalFoilShader(foilTop, foilBot, layout.height.toFloat())
                        layout.paint.alpha = lineAlpha
                        layout.draw(canvas)
                        layout.paint.shader = null
                        layout.paint.alpha = 255
                    } else if (composition == LyricComposition.WORD_AIR_REVEAL && i == approxIdx && lineAlpha > 20 && preSplitWords.size >= 2) {
                        // Design 18: WORD_AIR_REVEAL — each word smoothly rises & fades into mid-air as sung
                        val wordPaint = layout.paint
                        wordPaint.shader = null
                        wordPaint.style = Paint.Style.FILL
                        val prevAlign = wordPaint.textAlign
                        val prevSize = wordPaint.textSize
                        wordPaint.textAlign = Paint.Align.LEFT
                        val allWords = preSplitWords
                        val midSplit = if (allWords.size >= 5) (allWords.size + 1) / 2 else allWords.size
                        val numRows = if (midSplit < allWords.size) 2 else 1
                        val rowH = prevSize * 1.34f
                        val blockTop = (layout.height * 0.5f) - ((numRows - 1) * rowH * 0.5f) + prevSize * 0.34f
                        val spaceW = wordPaint.measureText(" ") * 1.15f
                        for (rIdx in 0 until numRows) {
                            val rStart = if (rIdx == 0) 0 else midSplit
                            val rEnd = if (rIdx == 0) midSplit else allWords.size
                            var rowW = 0f
                            for (k in rStart until rEnd) {
                                rowW += wordPaint.measureText(allWords[k])
                                if (k < rEnd - 1) rowW += spaceW
                            }
                            val rowFit = if (rowW > layout.width * 0.94f && rowW > 1f) (layout.width * 0.94f / rowW) else 1f
                            var curX = (layout.width - rowW * rowFit) * 0.5f
                            val rowY = blockTop + rIdx * rowH
                            wordPaint.textSize = prevSize * rowFit
                            val fitSpace = spaceW * rowFit
                            for (k in rStart until rEnd) {
                                val wTxt = allWords[k]
                                val wW = wordPaint.measureText(wTxt)
                                val wordStartFrac = (k.toFloat() / allWords.size.toFloat()) * 0.88f
                                val reveal = ((totalSweepFrac - wordStartFrac) / 0.14f).coerceIn(0f, 1f)
                                val eased = reveal * reveal * (3f - 2f * reveal)
                                val wAlpha = (lineAlpha * (0.08f + 0.92f * eased)).toInt().coerceIn(0, 255)
                                val riseY = (1f - eased) * density * 11f
                                wordPaint.color = (if (eased > 0.35f) lineSungRgb else lineUnsungRgb) or (wAlpha shl 24)
                                canvas.drawText(wTxt, curX, rowY + riseY, wordPaint)
                                curX += wW + fitSpace
                            }
                        }
                        wordPaint.textSize = prevSize
                        wordPaint.textAlign = prevAlign
                    } else if (composition == LyricComposition.CENTER_OUT_BLOOM && i == approxIdx && lineAlpha > 20) {
                        // Design 19: CENTER_OUT_BLOOM — illuminates symmetrically outward from dead center
                        layout.paint.shader = null
                        layout.paint.style = Paint.Style.FILL
                        layout.paint.color = unsungTint
                        layout.draw(canvas)
                        val halfReveal = (layout.width * 0.52f) * totalSweepFrac.coerceIn(0.02f, 1f)
                        val midX = layout.width * 0.5f
                        canvas.save()
                        canvas.clipRect(midX - halfReveal, -24f, midX + halfReveal, layout.height + 24f)
                        layout.paint.color = sungTint
                        layout.draw(canvas)
                        canvas.restore()
                    } else if (composition == LyricComposition.SINGLE_WORD_PULSE && i == approxIdx && lineAlpha > 20 && preSplitWords.isNotEmpty()) {
                        // Design 20: SINGLE_WORD_PULSE — isolated massive active word centered with sleek progress tick
                        val wordPaint = layout.paint
                        wordPaint.shader = null
                        wordPaint.style = Paint.Style.FILL
                        val prevAlign = wordPaint.textAlign
                        val prevSize = wordPaint.textSize
                        val wIdx = (totalSweepFrac * preSplitWords.size).toInt().coerceIn(0, preSplitWords.lastIndex)
                        val activeWord = preSplitWords[wIdx]
                        wordPaint.textAlign = Paint.Align.CENTER
                        var bigSize = (prevSize * 1.44f).coerceAtMost(width * 0.15f)
                        wordPaint.textSize = bigSize
                        val mw = wordPaint.measureText(activeWord)
                        if (mw > layout.width * 0.92f && mw > 1f) {
                            bigSize *= (layout.width * 0.92f / mw)
                            wordPaint.textSize = bigSize
                        }
                        val midX = layout.width * 0.5f
                        val baseY = layout.height * 0.5f + bigSize * 0.34f
                        if (useActiveGlow) {
                            wordPaint.style = Paint.Style.STROKE
                            wordPaint.strokeWidth = density * 4.4f
                            wordPaint.strokeJoin = Paint.Join.ROUND
                            wordPaint.color = strokeGlowCol
                            canvas.drawText(activeWord, midX, baseY, wordPaint)
                            wordPaint.style = Paint.Style.FILL
                        }
                        wordPaint.color = sungTint
                        canvas.drawText(activeWord, midX, baseY, wordPaint)
                        // Sleek word-index progress tick below
                        val tickW = width * 0.18f
                        val tickY = baseY + density * 18f
                        ribbonPaint.style = Paint.Style.STROKE
                        ribbonPaint.strokeCap = Paint.Cap.ROUND
                        ribbonPaint.strokeWidth = density * 1.8f
                        ribbonPaint.color = (vibrantColor and 0x00FFFFFF) or (((lineAlpha * 0.72f).toInt().coerceIn(0, 195)) shl 24)
                        canvas.drawLine(midX - tickW * 0.5f, tickY, midX - tickW * 0.5f + tickW * totalSweepFrac.coerceIn(0.05f, 1f), tickY, ribbonPaint)
                        wordPaint.textSize = prevSize
                        wordPaint.textAlign = prevAlign
                    } else if (composition == LyricComposition.WHISPER_ECHO_DOUBLE && i == approxIdx && lineAlpha > 20) {
                        // Design 22: WHISPER_ECHO_DOUBLE — bass-breathing offset secondary echo behind razor-sharp thin active line
                        val echoOffX = density * (5.5f + beatReactor.bass * beatReactor.liveMix * 6.5f)
                        val echoOffY = density * 3.5f
                        val echoA = (lineAlpha * 0.18f).toInt().coerceIn(0, 52)
                        canvas.save()
                        canvas.translate(echoOffX, echoOffY)
                        layout.paint.shader = null
                        layout.paint.style = Paint.Style.FILL
                        layout.paint.color = (vibrantColor and 0x00FFFFFF) or (echoA shl 24)
                        layout.draw(canvas)
                        canvas.restore()
                        layout.paint.color = sungTint
                        layout.draw(canvas)
                    } else if (composition == LyricComposition.POSTER_STACK && i == approxIdx && lineAlpha > 20 && preSplitWords.size >= 2) {
                        // Design 11: POSTER_STACK — small tracked caps + massive 1.48x emotional hero keyword (fixed slot, zero wobble)
                        val wordPaint = layout.paint
                        wordPaint.shader = null
                        wordPaint.style = Paint.Style.FILL
                        val prevAlign = wordPaint.textAlign
                        val prevSize = wordPaint.textSize
                        wordPaint.textAlign = Paint.Align.LEFT
                        val allWords = preSplitWords
                        val heroIdx = allWords.indices.maxByOrNull { allWords[it].length } ?: 0
                        val midSplit = if (allWords.size >= 4) (allWords.size + 1) / 2 else allWords.size
                        val numRows = if (midSplit < allWords.size) 2 else 1
                        val rowH = prevSize * 1.45f
                        val blockTop = (layout.height * 0.5f) - ((numRows - 1) * rowH * 0.5f) + prevSize * 0.36f
                        val goldHeroColor = (0x00FFD56B) or (lineAlpha shl 24)
                        val baseSpace = prevSize * 0.28f
                        for (rIdx in 0 until numRows) {
                            val rStart = if (rIdx == 0) 0 else midSplit
                            val rEnd = if (rIdx == 0) midSplit else allWords.size
                            var rowW = 0f
                            for (k in rStart until rEnd) {
                                val isHero = (k == heroIdx)
                                val wLabel = if (!Romanizer.containsIndicScript(allWords[k]) && !isHero) allWords[k].uppercase(Locale.US) else allWords[k]
                                wordPaint.textSize = if (isHero) prevSize * 1.46f else prevSize * 0.72f
                                rowW += wordPaint.measureText(wLabel)
                                if (k < rEnd - 1) rowW += baseSpace
                            }
                            val rowFit = if (rowW > layout.width * 0.94f && rowW > 1f) (layout.width * 0.94f / rowW) else 1f
                            var curX = (layout.width - rowW * rowFit) * 0.5f
                            val rowY = blockTop + rIdx * rowH
                            for (k in rStart until rEnd) {
                                val isHero = (k == heroIdx)
                                val isSung = (k.toFloat() / allWords.size) <= totalSweepFrac + 0.06f
                                val wLabel = if (!Romanizer.containsIndicScript(allWords[k]) && !isHero) allWords[k].uppercase(Locale.US) else allWords[k]
                                wordPaint.textSize = (if (isHero) prevSize * 1.46f else prevSize * 0.72f) * rowFit
                                val wW = wordPaint.measureText(wLabel)
                                if (isHero && isSung && useActiveGlow) {
                                    wordPaint.style = Paint.Style.STROKE
                                    wordPaint.strokeWidth = density * 4.0f
                                    wordPaint.strokeJoin = Paint.Join.ROUND
                                    wordPaint.color = strokeGlowCol
                                    canvas.drawText(wLabel, curX, rowY, wordPaint)
                                    wordPaint.style = Paint.Style.FILL
                                }
                                wordPaint.color = when {
                                    isHero && isSung -> goldHeroColor
                                    isSung -> sungTint
                                    else -> unsungTint
                                }
                                canvas.drawText(wLabel, curX, rowY, wordPaint)
                                curX += wW + baseSpace * rowFit
                            }
                        }
                        wordPaint.textSize = prevSize
                        wordPaint.textAlign = prevAlign
                    } else if (composition == LyricComposition.RIBBON_WAVE && i == approxIdx && lineAlpha > 20 && preSplitWords.size in 2..9) {
                        // Design 16: RIBBON_WAVE — gentle breathing horizontal sine wave with fixed x-slots
                        val wordPaint = layout.paint
                        wordPaint.shader = null
                        wordPaint.style = Paint.Style.FILL
                        val prevAlign = wordPaint.textAlign
                        val prevSize = wordPaint.textSize
                        wordPaint.textAlign = Paint.Align.LEFT
                        val allWords = preSplitWords
                        val midSplit = if (allWords.size >= 5) (allWords.size + 1) / 2 else allWords.size
                        val numRows = if (midSplit < allWords.size) 2 else 1
                        val rowH = prevSize * 1.38f
                        val blockTop = (layout.height * 0.5f) - ((numRows - 1) * rowH * 0.5f) + prevSize * 0.34f
                        val spaceW = wordPaint.measureText(" ") * 1.15f
                        val wavePhase = (frameTimeNanos * 1e-9) * 1.75
                        for (rIdx in 0 until numRows) {
                            val rStart = if (rIdx == 0) 0 else midSplit
                            val rEnd = if (rIdx == 0) midSplit else allWords.size
                            var rowW = 0f
                            for (k in rStart until rEnd) {
                                rowW += wordPaint.measureText(allWords[k])
                                if (k < rEnd - 1) rowW += spaceW
                            }
                            val rowFit = if (rowW > layout.width * 0.94f && rowW > 1f) (layout.width * 0.94f / rowW) else 1f
                            var curX = (layout.width - rowW * rowFit) * 0.5f
                            val rowBaseY = blockTop + rIdx * rowH
                            wordPaint.textSize = prevSize * rowFit
                            val fitSpace = spaceW * rowFit
                            for (k in rStart until rEnd) {
                                val wTxt = allWords[k]
                                val wW = wordPaint.measureText(wTxt)
                                val dyWave = sin(wavePhase + k * 0.85).toFloat() * prevSize * 0.14f * (1f - lockBlend * 0.4f)
                                val isSung = (k.toFloat() / allWords.size) <= totalSweepFrac + 0.05f
                                wordPaint.color = if (isSung) sungTint else unsungTint
                                canvas.drawText(wTxt, curX, rowBaseY + dyWave, wordPaint)
                                curX += wW + fitSpace
                            }
                        }
                        wordPaint.textSize = prevSize
                        wordPaint.textAlign = prevAlign
                    } else if (composition == LyricComposition.NEON_HOLLOW) {
                        // Design 9: NEON_HOLLOW — hollow neon wireframe outline that flood-fills with solid light as sung!
                        layout.paint.shader = null
                        val neonStrokeCol = (vibrantColor and 0x00FFFFFF) or (((lineAlpha * (if (i == approxIdx) 0.92f else 0.52f)).toInt().coerceIn(0, 235)) shl 24)
                        layout.paint.style = Paint.Style.STROKE
                        layout.paint.strokeWidth = density * 1.55f
                        layout.paint.strokeJoin = Paint.Join.ROUND
                        layout.paint.color = neonStrokeCol
                        layout.draw(canvas)
                        if (i == approxIdx && totalSweepFrac > 0.01f && lineAlpha > 20) {
                            val lineCount = layout.lineCount.coerceAtLeast(1)
                            var totalW = 0f
                            for (l in 0 until lineCount) totalW += layout.getLineWidth(l).coerceAtLeast(1f)
                            var consumedW = 0f
                            val sungTargetW = totalW * totalSweepFrac
                            layout.paint.style = Paint.Style.FILL
                            layout.paint.color = sungTint
                            for (l in 0 until lineCount) {
                                val lw = layout.getLineWidth(l).coerceAtLeast(1f)
                                val localFrac = ((sungTargetW - consumedW) / lw).coerceIn(0f, 1f)
                                consumedW += lw
                                if (localFrac <= 0.005f) continue
                                val lTop = if (l == 0) layout.getLineTop(0).toFloat() - 24f else (layout.getLineBottom(l - 1) + layout.getLineTop(l)) * 0.5f
                                val lBot = if (l == lineCount - 1) layout.getLineBottom(l).toFloat() + 24f else (layout.getLineBottom(l) + layout.getLineTop(l + 1)) * 0.5f
                                val leftEdge = layout.getLineLeft(l)
                                canvas.save()
                                canvas.clipRect(-24f, lTop, leftEdge + lw * localFrac, lBot)
                                layout.draw(canvas)
                                canvas.restore()
                            }
                        }
                        layout.paint.style = Paint.Style.FILL
                    } else if (composition == LyricComposition.KINETIC_SPOTLIGHT && i == approxIdx && lineAlpha > 20 && layout.lineCount <= 2) {
                        // BeatWall v25.1 — KINETIC_SPOTLIGHT (Enlarged warm-gold hero word right inside the active line)
                        val wordPaint = layout.paint
                        wordPaint.shader = null
                        wordPaint.style = Paint.Style.FILL
                        val prevAlign = wordPaint.textAlign
                        val prevSize = wordPaint.textSize
                        wordPaint.textAlign = Paint.Align.LEFT
                        val allWords = preSplitWords
                        if (allWords.size >= 2) {
                            // BeatWall v26.7 — Strictly monotonic word spotlight + fixed slot geometry (ZERO backward jump, ZERO horizontal wobble!)
                            val heroIdx = (totalSweepFrac * allWords.size).toInt().coerceIn(0, allWords.lastIndex)
                            val midSplit = if (allWords.size >= 4) (allWords.size + 1) / 2 else allWords.size
                            val numRows = if (midSplit < allWords.size) 2 else 1
                            val rowH = prevSize * 1.32f
                            val blockTop = (layout.height * 0.5f) - ((numRows - 1) * rowH * 0.5f) + prevSize * 0.34f
                            val goldHeroColor = (0x00FFD56B) or (lineAlpha shl 24)
                            val goldGlowCol = (0x00F59E0B) or (((lineAlpha * 0.68f).toInt().coerceIn(0, 195)) shl 24)
                            wordPaint.textSize = prevSize
                            val spaceW = wordPaint.measureText(" ") * 1.18f
                            for (rIdx in 0 until numRows) {
                                val rStart = if (rIdx == 0) 0 else midSplit
                                val rEnd = if (rIdx == 0) midSplit else allWords.size
                                var rowW = 0f
                                for (k in rStart until rEnd) {
                                    rowW += wordPaint.measureText(allWords[k])
                                    if (k < rEnd - 1) rowW += spaceW
                                }
                                val rowFit = if (rowW > layout.width * 0.94f && rowW > 1f) (layout.width * 0.94f / rowW) else 1f
                                val drawnRowW = rowW * rowFit
                                var curX = (layout.width - drawnRowW) * 0.5f
                                val rowY = blockTop + rIdx * rowH
                                wordPaint.textSize = prevSize * rowFit
                                val fittedSpaceW = spaceW * rowFit
                                for (k in rStart until rEnd) {
                                    val wText = allWords[k]
                                    val slotW = wordPaint.measureText(wText)
                                    val isHero = (k == heroIdx)
                                    val isSung = (k.toFloat() / allWords.size) <= totalSweepFrac + 0.04f
                                    if (isHero) {
                                        // Scale gently around the word's own center so neighboring words NEVER shift!
                                        val wordCx = curX + slotW * 0.5f
                                        val wordCy = rowY - prevSize * rowFit * 0.30f
                                        canvas.save()
                                        canvas.scale(1.07f, 1.07f, wordCx, wordCy)
                                        if (useActiveGlow) {
                                            wordPaint.style = Paint.Style.STROKE
                                            wordPaint.strokeWidth = density * 4.4f
                                            wordPaint.strokeJoin = Paint.Join.ROUND
                                            wordPaint.color = goldGlowCol
                                            canvas.drawText(wText, curX, rowY, wordPaint)
                                            wordPaint.style = Paint.Style.FILL
                                        }
                                        wordPaint.color = goldHeroColor
                                        canvas.drawText(wText, curX, rowY, wordPaint)
                                        canvas.restore()
                                    } else {
                                        wordPaint.color = if (isSung) sungTint else unsungTint
                                        canvas.drawText(wText, curX, rowY, wordPaint)
                                    }
                                    curX += slotW + fittedSpaceW
                                }
                            }
                            wordPaint.textSize = prevSize
                            wordPaint.textAlign = prevAlign
                        } else {
                            wordPaint.color = sungTint
                            layout.draw(canvas)
                        }
                    } else if (releaseFade > 0.02f) {
                        layout.paint.shader = null
                        layout.paint.style = Paint.Style.FILL
                        layout.paint.color = ColorUtils.blendARGB(unsungTint, sungTint, releaseFade)
                        layout.draw(canvas)
                    } else if (i != approxIdx || totalSweepFrac <= 0.005f || lineAlpha < 20) {
                        layout.paint.shader = null
                        layout.paint.style = Paint.Style.FILL
                        layout.paint.color = unsungTint
                        layout.draw(canvas)
                    } else if (totalSweepFrac >= 0.995f) {
                        if (useActiveGlow) {
                            layout.paint.shader = null
                            layout.paint.style = Paint.Style.STROKE
                            layout.paint.strokeWidth = density * 3.8f
                            layout.paint.strokeJoin = Paint.Join.ROUND
                            layout.paint.color = strokeGlowCol
                            layout.draw(canvas)
                        }
                        layout.paint.style = Paint.Style.FILL
                        if (isVibrantInkLine && layout.width > 10) {
                            val inkSh = getCachedSweepShader(sungTint, chorusInkTint)
                            shaderMatrix.reset()
                            shaderMatrix.setScale((layout.width * 0.72f).coerceAtLeast(120f), 1f)
                            shaderMatrix.postTranslate(layout.width * 0.50f, 0f)
                            inkSh.setLocalMatrix(shaderMatrix)
                            layout.paint.shader = inkSh
                        } else {
                            layout.paint.shader = null
                            layout.paint.color = sungTint
                        }
                        layout.draw(canvas)
                        layout.paint.shader = null
                    } else {
                        val lineCount = layout.lineCount.coerceAtLeast(1)
                        var totalW = 0f
                        for (l in 0 until lineCount) {
                            totalW += layout.getLineWidth(l).coerceAtLeast(1f)
                        }
                        var consumedW = 0f
                        val sungTargetW = totalW * totalSweepFrac
                        val baseSweepShader = getCachedSweepShader(sungTint, unsungTint)

                        if (useActiveGlow) {
                            layout.paint.shader = null
                            layout.paint.style = Paint.Style.STROKE
                            layout.paint.strokeWidth = density * 3.6f
                            layout.paint.strokeJoin = Paint.Join.ROUND
                            layout.paint.color = strokeGlowCol
                            layout.draw(canvas)
                        }
                        layout.paint.style = Paint.Style.FILL
                        for (l in 0 until lineCount) {
                            val lw = layout.getLineWidth(l).coerceAtLeast(1f)
                            val localFrac = ((sungTargetW - consumedW) / lw).coerceIn(0f, 1f)
                            consumedW += lw

                            val lTop = if (l == 0) layout.getLineTop(0).toFloat() - 24f else {
                                (layout.getLineBottom(l - 1) + layout.getLineTop(l)) * 0.5f
                            }
                            val lBot = if (l == lineCount - 1) layout.getLineBottom(l).toFloat() + 24f else {
                                (layout.getLineBottom(l) + layout.getLineTop(l + 1)) * 0.5f
                            }
                            val leftEdge = layout.getLineLeft(l)

                            canvas.save()
                            canvas.clipRect(-24f, lTop, layout.width + 24f, lBot)

                            if (localFrac <= 0.005f) {
                                layout.paint.shader = null
                                layout.paint.color = unsungTint
                            } else if (localFrac >= 0.995f) {
                                layout.paint.shader = null
                                layout.paint.color = sungTint
                            } else {
                                val sweepX = leftEdge + lw * localFrac
                                val softEdge = 12f // ~24px crisp letter-by-letter Shade 1 -> Shade 2 transition
                                shaderMatrix.reset()
                                shaderMatrix.setScale(softEdge, 1f)
                                shaderMatrix.postTranslate(sweepX, 0f)
                                baseSweepShader.setLocalMatrix(shaderMatrix)
                                layout.paint.shader = baseSweepShader
                            }
                            layout.draw(canvas)
                            canvas.restore()
                        }
                        layout.paint.shader = null
                    }
                    // Design 12: WATERLINE_MIRROR — vertically flipped 15% opacity reflection beneath active line
                    if (composition == LyricComposition.WATERLINE_MIRROR && i == approxIdx && lineAlpha > 24) {
                        val reflAlpha = (lineAlpha * 0.16f).toInt().coerceIn(0, 44)
                        canvas.save()
                        canvas.translate(0f, layout.height + density * 10f)
                        canvas.scale(1f, -0.55f, layout.width * 0.5f, 0f)
                        canvas.translate(0f, -layout.height.toFloat())
                        layout.paint.shader = null
                        layout.paint.style = Paint.Style.FILL
                        layout.paint.color = (lineSungRgb and 0x00FFFFFF) or (reflAlpha shl 24)
                        layout.draw(canvas)
                        canvas.restore()
                    }
                    // Design 13: TYPEWRITER_NOTEBOOK — softly blinking live vertical ink cursor at vocal sweep edge
                    if (composition == LyricComposition.TYPEWRITER_NOTEBOOK && i == approxIdx && lineAlpha > 24 && totalSweepFrac < 0.99f) {
                        val lc = layout.lineCount.coerceAtLeast(1)
                        var totW = 0f
                        for (l in 0 until lc) totW += layout.getLineWidth(l).coerceAtLeast(1f)
                        var accW = 0f
                        val targetW = totW * totalSweepFrac
                        var curLine = 0
                        var curFrac = 0f
                        for (l in 0 until lc) {
                            val lw = layout.getLineWidth(l).coerceAtLeast(1f)
                            if (targetW <= accW + lw || l == lc - 1) {
                                curLine = l
                                curFrac = ((targetW - accW) / lw).coerceIn(0f, 1f)
                                break
                            }
                            accW += lw
                        }
                        val blink = 0.45f + 0.55f * (0.5f + 0.5f * sin((frameTimeNanos * 1e-9) * 6.0).toFloat())
                        val cursorX = layout.getLineLeft(curLine) + layout.getLineWidth(curLine) * curFrac + density * 3f
                        val cursorTop = layout.getLineTop(curLine).toFloat() + density * 3f
                        val cursorBot = layout.getLineBottom(curLine).toFloat() - density * 3f
                        ribbonPaint.style = Paint.Style.STROKE
                        ribbonPaint.strokeCap = Paint.Cap.ROUND
                        ribbonPaint.strokeWidth = density * 2.0f
                        ribbonPaint.color = ColorUtils.blendARGB(vibrantColor, 0xFFFFFDF8.toInt(), 0.60f)
                        ribbonPaint.alpha = (lineAlpha * blink * 0.90f).toInt().coerceIn(0, 235)
                        canvas.drawLine(cursorX, cursorTop, cursorX, cursorBot, ribbonPaint)
                    }
                    // Design 24: CINEMA_HORIZON_RAILS — top & bottom horizontal framing rails widening with vocal sweep
                    if (composition == LyricComposition.CINEMA_HORIZON_RAILS && i == approxIdx && lineAlpha > 24) {
                        val railHalf = (layout.width * (0.20f + 0.24f * totalSweepFrac)).coerceAtMost(layout.width * 0.46f)
                        val midX = layout.width * 0.5f
                        ribbonPaint.style = Paint.Style.STROKE
                        ribbonPaint.strokeCap = Paint.Cap.ROUND
                        ribbonPaint.strokeWidth = density * 1.15f
                        ribbonPaint.color = ColorUtils.blendARGB(vibrantColor, 0xFFFFFDF8.toInt(), 0.45f)
                        ribbonPaint.alpha = (lineAlpha * 0.62f).toInt().coerceIn(0, 170)
                        canvas.drawLine(midX - railHalf, -density * 11f, midX + railHalf, -density * 11f, ribbonPaint)
                        canvas.drawLine(midX - railHalf, layout.height + density * 11f, midX + railHalf, layout.height + density * 11f, ribbonPaint)
                    }
                    // Design 15: COUPLET_PROGRESS — sleek glowing vocal-progress hairline right under the active line
                    if (composition == LyricComposition.COUPLET_PROGRESS && i == approxIdx && lineAlpha > 24) {
                        val barW = (width * 0.54f).coerceAtMost(layout.width * 0.85f)
                        val barLeft = (layout.width - barW) * 0.5f
                        val barY = layout.height + density * 14f
                        ribbonPaint.style = Paint.Style.STROKE
                        ribbonPaint.strokeCap = Paint.Cap.ROUND
                        ribbonPaint.strokeWidth = density * 1.8f
                        ribbonPaint.color = (unsungRgb and 0x00FFFFFF) or (((lineAlpha * 0.22f).toInt().coerceIn(0, 60)) shl 24)
                        canvas.drawLine(barLeft, barY, barLeft + barW, barY, ribbonPaint)
                        val fillEnd = barLeft + barW * totalSweepFrac.coerceIn(0.02f, 1f)
                        ribbonPaint.color = ColorUtils.blendARGB(vibrantColor, 0xFFFFFDF8.toInt(), 0.55f)
                        ribbonPaint.alpha = (lineAlpha * 0.88f).toInt().coerceIn(0, 230)
                        canvas.drawLine(barLeft, barY, fillEnd, barY, ribbonPaint)
                    }
                    layout.paint.clearShadowLayer()
                }

                canvas.restore()

                // BeatWall v26.6: Optional Offline Devanagari / Odia Phonetic Romanization Subtitle
                if (i == approxIdx && auraConfig.phoneticRomanization && lineAlpha > 28 && i in state.lyrics.indices) {
                    val rawLine = state.lyrics[i].text.trim()
                    if (Romanizer.containsIndicScript(rawLine)) {
                        val roman = if (cachedRomanSrc == rawLine) cachedRomanOut else {
                            val conv = Romanizer.toPhoneticLatin(rawLine)
                            cachedRomanSrc = rawLine
                            cachedRomanOut = conv
                            conv
                        }
                        if (roman.isNotBlank()) {
                            val subAlpha = (lineAlpha * 0.78f).toInt().coerceIn(0, 205)
                            romanSubPaint.textSize = (layout.paint.textSize * 0.42f).coerceIn(density * 10.5f, density * 15.5f)
                            val subText = ellipsize(roman, romanSubPaint, width * 0.86f)
                            val halfScaledH = (layout.height * 0.5f) * scale
                            val subY = yPos + (layout.height * 0.5f) + halfScaledH + romanSubPaint.textSize * 1.05f
                            if (subY < clipBottom - density * 8f) {
                                romanSubPaint.style = Paint.Style.STROKE
                                romanSubPaint.strokeWidth = density * 2.6f
                                romanSubPaint.strokeJoin = Paint.Join.ROUND
                                romanSubPaint.color = Color.argb((subAlpha * 0.65f).toInt().coerceIn(0, 165), 6, 8, 14)
                                canvas.drawText(subText, width * 0.50f, subY, romanSubPaint)
                                romanSubPaint.style = Paint.Style.FILL
                                romanSubPaint.color = (unsungRgb and 0x00FFFFFF) or (subAlpha shl 24)
                                canvas.drawText(subText, width * 0.50f, subY, romanSubPaint)
                            }
                        }
                    }
                }
            }
        }

        private fun ellipsize(text: String, paint: TextPaint, maxW: Float): String {
            if (paint.measureText(text) <= maxW) return text
            var cut = text
            while (cut.length > 3 && paint.measureText("$cut…") > maxW) {
                cut = cut.dropLast(1)
            }
            return "$cut…"
        }
    }
}
