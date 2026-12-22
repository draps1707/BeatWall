package com.beatwall.lyrics.spotify

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.beatwall.lyrics.MediaSessionTracker
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * BeatWall v23.3 — Gentle Sleep Fade Controller
 *
 * 30-minute sleep timer with a smooth 30-second volume fade-out, clean pause,
 * and automatic volume restoration so your phone isn't muted the next morning.
 */
object SleepFadeController {

    private const val DURATION_MS = 30L * 60L * 1000L
    private const val FADE_WINDOW_MS = 30_000L
    private const val FADE_STEP_MS = 1_500L
    private const val IDLE_WIDGET_TICK_MS = 60_000L
    private const val ACTION_SLEEP_FADE_ALARM = "com.beatwall.lyrics.ACTION_SLEEP_FADE_ALARM"

    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var savedOriginalVolume: Int = -1
    private var isFading: Boolean = false
    private var lastDisplayedMin: Int = -1
    private var alarmRegistered: Boolean = false

    private val alarmReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: android.content.Intent?) {
            if (intent?.action != ACTION_SLEEP_FADE_ALARM) return
            val ctx = context.applicationContext
            appContext = ctx
            handler.removeCallbacks(tickRunnable)
            handler.post(tickRunnable)
        }
    }

    private fun ensureAlarmReceiver(ctx: Context) {
        if (alarmRegistered) return
        try {
            val filter = android.content.IntentFilter(ACTION_SLEEP_FADE_ALARM)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(alarmReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(alarmReceiver, filter)
            }
            alarmRegistered = true
        } catch (_: Throwable) {
        }
    }

    private fun alarmPendingIntent(ctx: Context): android.app.PendingIntent {
        val intent = android.content.Intent(ACTION_SLEEP_FADE_ALARM).setPackage(ctx.packageName)
        return android.app.PendingIntent.getBroadcast(
            ctx,
            4091,
            intent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun scheduleWakeAlarm(ctx: Context, triggerAtMs: Long) {
        try {
            ensureAlarmReceiver(ctx)
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager ?: return
            am.setAndAllowWhileIdle(
                android.app.AlarmManager.RTC_WAKEUP,
                triggerAtMs,
                alarmPendingIntent(ctx)
            )
        } catch (_: Throwable) {
        }
    }

    private fun cancelWakeAlarm(ctx: Context) {
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager ?: return
            am.cancel(alarmPendingIntent(ctx))
        } catch (_: Throwable) {
        }
    }

    private val tickRunnable: Runnable = object : Runnable {
        override fun run() {
            val ctx = appContext ?: return
            val endMs = SpotifyPrefsStore.getSleepTimerEndMs(ctx)
            if (endMs <= 0L) {
                resetInternal()
                return
            }

            val remaining = endMs - System.currentTimeMillis()
            if (remaining <= 0L) {
                finishSleepFade(ctx)
                return
            }

            val pm = try { ctx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager } catch (_: Throwable) { null }
            val interactive = pm?.isInteractive ?: true
            if (interactive) {
                val minsLeft = ceil(remaining / 60_000.0).toInt().coerceAtLeast(1)
                if (minsLeft != lastDisplayedMin) {
                    lastDisplayedMin = minsLeft
                    try {
                        MoodDialWidgetProvider.refreshAllWidgets(ctx)
                    } catch (_: Throwable) {
                    }
                }
            }

            if (remaining <= FADE_WINDOW_MS) {
                cancelWakeAlarm(ctx)
                applyFadeStep(ctx, remaining)
                handler.postDelayed(this, FADE_STEP_MS)
            } else if (interactive) {
                // Refresh widget countdown once per minute only while screen is on.
                val msUntilNextMin = (remaining % 60_000L).let { if (it in 500L..59_500L) it else IDLE_WIDGET_TICK_MS }
                val nextDelay = minOf(msUntilNextMin, (remaining - FADE_WINDOW_MS).coerceAtLeast(1_000L))
                handler.postDelayed(this, nextDelay)
            }
        }
    }

    fun start(context: Context, durationMin: Int) {
        val ctx = context.applicationContext
        appContext = ctx
        val mins = durationMin.coerceIn(15, 60)
        SpotifyPrefsStore.setSleepDefaultMinutes(ctx, mins)
        val targetEnd = System.currentTimeMillis() + mins.toLong() * 60L * 1000L
        SpotifyPrefsStore.setSleepTimerEndMs(ctx, targetEnd)
        savedOriginalVolume = -1
        isFading = false
        lastDisplayedMin = mins
        handler.removeCallbacks(tickRunnable)
        val fadeStartMs = targetEnd - FADE_WINDOW_MS
        scheduleWakeAlarm(ctx, fadeStartMs)
        handler.postDelayed(tickRunnable, minOf(IDLE_WIDGET_TICK_MS, (fadeStartMs - System.currentTimeMillis()).coerceAtLeast(1_000L)))
        MoodDialWidgetProvider.refreshAllWidgets(ctx)
        handler.post {
            Toast.makeText(ctx, "☾ Sleep Fade set · $mins min", Toast.LENGTH_SHORT).show()
        }
    }

    fun toggle30Min(context: Context): Boolean {
        val ctx = context.applicationContext
        appContext = ctx
        val currentEnd = SpotifyPrefsStore.getSleepTimerEndMs(ctx)
        val now = System.currentTimeMillis()
        if (currentEnd > now) {
            cancel(ctx, showToast = true)
            return false
        }
        start(ctx, SpotifyPrefsStore.getSleepDefaultMinutes(ctx))
        return true
    }

    fun cancel(context: Context, showToast: Boolean = false) {
        val ctx = context.applicationContext
        handler.removeCallbacks(tickRunnable)
        cancelWakeAlarm(ctx)
        if (isFading && savedOriginalVolume >= 0) {
            restoreVolumeSilently(ctx, savedOriginalVolume)
        }
        SpotifyPrefsStore.setSleepTimerEndMs(ctx, 0L)
        resetInternal()
        MoodDialWidgetProvider.refreshAllWidgets(ctx)
        if (showToast) {
            handler.post {
                Toast.makeText(ctx, "☾ Sleep Fade cancelled", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun ensureResumedIfActive(context: Context) {
        val ctx = context.applicationContext
        val endMs = SpotifyPrefsStore.getSleepTimerEndMs(ctx)
        if (endMs > System.currentTimeMillis()) {
            appContext = ctx
            handler.removeCallbacks(tickRunnable)
            handler.post(tickRunnable)
        } else if (endMs > 0L) {
            cancelWakeAlarm(ctx)
            SpotifyPrefsStore.setSleepTimerEndMs(ctx, 0L)
        }
    }

    fun getRemainingMinutes(context: Context): Int {
        val endMs = SpotifyPrefsStore.getSleepTimerEndMs(context)
        val rem = endMs - System.currentTimeMillis()
        if (rem <= 0L) return 0
        return ceil(rem / 60_000.0).toInt().coerceAtLeast(1)
    }

    private fun applyFadeStep(ctx: Context, remainingMs: Long) {
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (!isFading) {
                isFading = true
                savedOriginalVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            }
            if (savedOriginalVolume <= 0) return
            val frac = (remainingMs.toFloat() / FADE_WINDOW_MS.toFloat()).coerceIn(0f, 1f)
            val targetVol = (savedOriginalVolume * frac).roundToInt().coerceIn(0, savedOriginalVolume)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
        } catch (_: Throwable) {
        }
    }

    private fun finishSleepFade(ctx: Context) {
        val am = try { ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager } catch (_: Throwable) { null }
        val origVol = if (savedOriginalVolume >= 0) {
            savedOriginalVolume
        } else {
            try { am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1 } catch (_: Throwable) { -1 }
        }
        SpotifyPrefsStore.setSleepTimerEndMs(ctx, 0L)
        resetInternal()

        try {
            am?.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        } catch (_: Throwable) {
        }

        try {
            MediaSessionTracker.getInstance(ctx).pauseIfPlaying()
        } catch (_: Throwable) {
        }

        // Restore original media volume silently after playback is paused
        if (origVol > 0) {
            handler.postDelayed({
                restoreVolumeSilently(ctx, origVol)
            }, 1_100L)
        }

        try {
            MoodDialWidgetProvider.refreshAllWidgets(ctx)
        } catch (_: Throwable) {
        }
    }

    private fun restoreVolumeSilently(ctx: Context, vol: Int) {
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, vol.coerceIn(0, maxVol), 0)
        } catch (_: Throwable) {
        }
    }

    private fun resetInternal() {
        savedOriginalVolume = -1
        isFading = false
        lastDisplayedMin = -1
    }
}
