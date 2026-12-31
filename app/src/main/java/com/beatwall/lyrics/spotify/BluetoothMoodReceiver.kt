package com.beatwall.lyrics.spotify

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BeatWall v22.0 — Zero-Tap Bluetooth Auto-Pilot (Galaxy Buds2 Pro & Android Auto / Car)
 *
 * Strictly guarded so it NEVER interrupts calls, active playback, or brief earbud removals:
 * - Only fires for user-selected paired Bluetooth devices
 * - Aborts if phone is in a call/ringing or if audio is already playing
 * - Enforces a 15-minute cooldown between automatic triggers
 */
class BluetoothMoodReceiver : BroadcastReceiver() {

    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) {
            val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
            if (state != BluetoothProfile.STATE_CONNECTED) return
        } else if (action != BluetoothDevice.ACTION_ACL_CONNECTED) {
            return
        }

        val appCtx = context.applicationContext
        val allowedDevices = SpotifyPrefsStore.getAutoPlayBtDevices(appCtx)
        if (allowedDevices.isEmpty()) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        val devName = try { device?.name.orEmpty().trim() } catch (_: Throwable) { "" }
        if (devName.isBlank()) return

        val devLower = devName.lowercase(Locale.US)
        val matched = allowedDevices.any { saved ->
            val s = saved.trim().lowercase(Locale.US)
            s.isNotEmpty() && (devLower == s || (devLower.length >= 4 && s.length >= 4 && (devLower.contains(s) || s.contains(devLower))))
        }
        if (!matched) return

        // Safety Guard 1 (BeatWall v31.7.9):
        // - 0..45s: Hard duplicate-broadcast debounce (Mahindra fires 2 BT broadcasts ~6.7s apart; Buds fire 3-4).
        // - 45s..15m: Short stop (petrol pump / ATM / chai break) -> auto-resume paused song instead of staying silent!
        // - > 15m: Fresh BeatFlow roll.
        val now = System.currentTimeMillis()
        val lastEventForDevice = perDeviceLastEventMs[devLower] ?: 0L
        if (now - lastEventForDevice < DUPLICATE_DEBOUNCE_MS) {
            DriveDiagnosticsLog.record(appCtx, "BT_CONNECT", "dev='$devName' action=SKIP_DEBOUNCE", channel = DiagChannel.DRIVE)
            return
        }
        val lastRollForDevice = perDeviceLastTriggerMs[devLower] ?: 0L
        val isShortStopReconnect = (lastRollForDevice > 0L && now - lastRollForDevice < COOLDOWN_MS)

        // Safety Guard 2: Never interrupt phone calls or already-playing music/podcasts
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            val mode = am.mode
            if (mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_IN_COMMUNICATION ||
                mode == AudioManager.MODE_RINGTONE
            ) {
                DriveDiagnosticsLog.record(appCtx, "BT_CONNECT", "dev='$devName' action=SKIP_CALL mode=$mode", channel = DiagChannel.DRIVE)
                return
            }
            if (am.isMusicActive) {
                DriveDiagnosticsLog.record(appCtx, "BT_CONNECT", "dev='$devName' action=SKIP_MUSIC_ACTIVE", channel = DiagChannel.DRIVE)
                return
            }
        }

        perDeviceLastEventMs[devLower] = now
        if (!isShortStopReconnect) {
            perDeviceLastTriggerMs[devLower] = now
            SpotifyPrefsStore.setLastBtAutoTriggerMs(appCtx, now)
        }
        val isCarDevice = listOf("car", "auto", "toyota", "honda", "hyundai", "kia", "suzuki", "maruti", "tata", "mahindra", "bmw", "audi", "ford", "vw", "skoda", "mg", "handsfree")
            .any { devLower.contains(it) }
        val isBudsDevice = listOf("bud", "ear", "headphone", "airpod", "pod", "sony", "bose", "jbl", "sennheiser")
            .any { devLower.contains(it) }
        when {
            isCarDevice -> SpotifyPrefsStore.setAudioRouteContext(appCtx, "CAR")
            isBudsDevice -> SpotifyPrefsStore.setAudioRouteContext(appCtx, "BUDS")
        }
        val pending = goAsync()
        val mainHandler = Handler(Looper.getMainLooper())
        val finished = AtomicBoolean(false)
        val finishOnce = {
            if (finished.compareAndSet(false, true)) {
                try { pending.finish() } catch (_: Throwable) {}
            }
        }
        mainHandler.postDelayed({ finishOnce() }, 8_500L)

        SpotifyMoodEngine.appIoScope.launch {
            try {
                // Wait 1.8s for Android Auto / Galaxy Buds audio route to settle
                delay(1800L)
                // Re-check that user or Android Auto didn't already start music/roll during the 1.8s settle
                if (SpotifyMoodEngine.isRollInFlightOrRecent()) {
                    perDeviceLastTriggerMs.remove(devLower, now)
                    DriveDiagnosticsLog.record(appCtx, "BT_CONNECT", "dev='$devName' car=$isCarDevice buds=$isBudsDevice action=SKIP_ROLL_ACTIVE", channel = DiagChannel.DRIVE)
                    return@launch
                }
                val amLater = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (amLater?.isMusicActive == true) {
                    perDeviceLastTriggerMs.remove(devLower, now)
                    DriveDiagnosticsLog.record(appCtx, "BT_CONNECT", "dev='$devName' car=$isCarDevice buds=$isBudsDevice action=SKIP_MUSIC_ACTIVE_LATER", channel = DiagChannel.DRIVE)
                    return@launch
                }

                val tracker = com.beatwall.lyrics.MediaSessionTracker.getInstance(appCtx)
                val curSlot = MoodDialMatrix.detectMicroSlot(appCtx)
                val recentlyPlaying = isShortStopReconnect ||
                    ((System.currentTimeMillis() - tracker.getLastActivePlayMs()) in 1L..(3L * 60L * 1000L))
                if (recentlyPlaying) {
                    val live = tracker.getCurrentState()
                    val pausedTitle = live?.title?.trim().orEmpty().ifBlank {
                        SpotifyPrefsStore.getNowPlayingWidgetTitle(appCtx).orEmpty()
                    }
                    val pausedArtist = live?.artist?.trim().orEmpty().ifBlank {
                        SpotifyPrefsStore.getNowPlayingWidgetArtist(appCtx).orEmpty()
                    }
                    val sacredSafe = !curSlot.isSacredLocked ||
                        (pausedTitle.isNotBlank() && MoodDialMatrix.isMorningSacredVerified(pausedTitle, pausedArtist, ""))
                    if (sacredSafe) {
                        val actionLabel = if (isShortStopReconnect) "RESUME_SHORT_STOP" else "RESUME_RECENT"
                        DriveDiagnosticsLog.record(appCtx, "BT_CONNECT", "dev='$devName' car=$isCarDevice buds=$isBudsDevice action=$actionLabel", flushNow = true, channel = DiagChannel.DRIVE)
                        val resumed = tracker.resumePlayback() || SpotifyMoodEngine.resumePausedSpotifyPlayback(appCtx)
                        if (resumed) {
                            MoodDialWidgetProvider.refreshAllWidgets(appCtx)
                            return@launch
                        }
                    }
                }
                if (isShortStopReconnect) {
                    perDeviceLastTriggerMs[devLower] = now
                    SpotifyPrefsStore.setLastBtAutoTriggerMs(appCtx, now)
                }

                val rawPreset = when {
                    isCarDevice -> MoodPreset.fromId(SpotifyPrefsStore.getCarDefaultMoodId(appCtx))
                    isBudsDevice -> MoodPreset.fromId(SpotifyPrefsStore.getBudsDefaultMoodId(appCtx))
                    else -> MoodPreset.AUTO_PILOT
                }
                val targetPreset = if (curSlot.isSacredLocked && rawPreset != MoodPreset.AUTO_PILOT && rawPreset != MoodPreset.SACRED && rawPreset != MoodPreset.VEDIC_MANTRAS) {
                    MoodPreset.AUTO_PILOT
                } else {
                    rawPreset
                }
                DriveDiagnosticsLog.record(appCtx, "BT_CONNECT", "dev='$devName' car=$isCarDevice buds=$isBudsDevice action=TRIGGER preset=${targetPreset.shortLabel}", flushNow = true, channel = DiagChannel.DRIVE)
                SpotifyPrefsStore.setActiveMoodId(appCtx, targetPreset.id)
                MoodDialWidgetProvider.refreshAllWidgets(appCtx, statusOverride = "${targetPreset.shortLabel} · $devName")

                val res = SpotifyMoodEngine.triggerMood(appCtx, targetPreset)
                if (!res.success) {
                    perDeviceLastTriggerMs.remove(devLower, now)
                }
                mainHandler.post {
                    Toast.makeText(appCtx, "$devName · ${res.message}", Toast.LENGTH_LONG).show()
                }
                MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            } catch (_: Throwable) {
                MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            } finally {
                finishOnce()
            }
        }
    }

    companion object {
        private const val DUPLICATE_DEBOUNCE_MS = 45L * 1000L
        private const val COOLDOWN_MS = 15L * 60L * 1000L
        private val perDeviceLastEventMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private val perDeviceLastTriggerMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    }
}
