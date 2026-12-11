package com.beatwall.lyrics

import android.app.NotificationManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.PowerManager
import android.os.SystemClock
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * BeatWall v21.0 — S23 Ultra Smart Sense Engine
 *
 * Ultra-lightweight hardware & OS awareness with zero mic usage, zero polling, and < 1 KB RAM:
 * - Ambient Light Sensor (Sensor.TYPE_LIGHT): only registered while visible & awake; computes
 *   smooth roomDarkness (0..1) and sunlightBoost (0..1).
 * - Midnight Velvet: combines real dark room (< 8 lux) and late-night hours (22:30..05:30) into
 *   a gentle OLED-friendly dimming factor (0..1) so night checking feels silky, never glaring.
 * - Do Not Disturb / Bedtime Zen Mode: event-driven check via NotificationManager.
 * - Charging Shimmer (2.2s) & Fingerprint Unlock Ripple (0.65s): short-lived visual pulses that
 *   settle cleanly back to 0 FPS once complete.
 */
class DeviceSenseEngine(private val appContext: Context) {

    private val sensorManager: SensorManager? =
        appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val notificationManager: NotificationManager? =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    private val powerManager: PowerManager? =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private var lightRegistered = false
    private var thermalRegistered = false
    @Volatile private var thermalStatus = PowerManager.THERMAL_STATUS_NONE

    /** True when S23 Ultra is moderately warm — BeatWall automatically dials down FPS & tilt to help cool down. */
    val isWarm: Boolean
        get() = thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE

    /** True when S23 Ultra is hot — BeatWall pauses non-essential visual effects until temperature drops. */
    val isHot: Boolean
        get() = thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        thermalStatus = status
    }
    @Volatile private var lastLux = -1f

    /** 0 = bright room/outdoors, 1 = pitch-dark room (< 5 lux). */
    var roomDarkness = 0f
        private set

    /** 0 = indoor, 1 = bright outdoor sunlight (> 4000 lux). */
    var sunlightBoost = 0f
        private set

    /** Combined Midnight Velvet OLED dimming factor (0..1). */
    var nightVelvet = 0f
        private set

    /** True when Do Not Disturb / Bedtime interruption filter is active. */
    @Volatile var isZenDnd = false
        private set

    /** 0..1 liquid-light charging shimmer progress (decays over 2.2s). */
    var chargingShimmer = 0f
        private set
    private var chargingShimmerAge = 99f

    /** 0..1 ultrasonic fingerprint unlock ripple progress (decays over 0.65s). */
    var unlockRipple = 0f
        private set
    private var unlockRippleAge = 99f

    private var lastClockCheckMs = 0L
    private var clockNightFactor = 0f

    private val lightListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val lux = event.values.firstOrNull() ?: return
            if (lux >= 0f) {
                lastLux = lux
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun setSensorsActive(active: Boolean) {
        val sm = sensorManager ?: return
        if (active && !lightRegistered) {
            val lightSensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
            if (lightSensor != null) {
                try {
                    sm.registerListener(lightListener, lightSensor, SensorManager.SENSOR_DELAY_NORMAL)
                    lightRegistered = true
                } catch (_: Throwable) {
                }
            }
            refreshDndState()
            if (!thermalRegistered && powerManager != null) {
                try {
                    thermalStatus = powerManager.currentThermalStatus
                    powerManager.addThermalStatusListener(thermalListener)
                    thermalRegistered = true
                } catch (_: Throwable) {
                }
            }
        } else if (!active && lightRegistered) {
            try {
                sm.unregisterListener(lightListener)
            } catch (_: Throwable) {
            }
            lightRegistered = false
        }
    }

    fun refreshDndState() {
        val nm = notificationManager ?: return
        isZenDnd = try {
            val filter = nm.currentInterruptionFilter
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } catch (_: Throwable) {
            false
        }
    }

    fun triggerChargingShimmer() {
        chargingShimmerAge = 0f
        chargingShimmer = 1f
    }

    fun triggerUnlockRipple() {
        unlockRippleAge = 0f
        unlockRipple = 1f
    }

    fun hasActivePulse(): Boolean {
        return chargingShimmer > 0.008f || unlockRipple > 0.008f
    }

    fun step(dtSec: Float, smartSenseEnabled: Boolean) {
        val dt = dtSec.coerceIn(0.001f, 0.05f)

        // Charging shimmer (2.2s smooth curve)
        if (chargingShimmerAge < 2.2f) {
            chargingShimmerAge += dt
            val t = (chargingShimmerAge / 2.2f).coerceIn(0f, 1f)
            chargingShimmer = (1f - t) * (1f - t)
        } else {
            chargingShimmer = 0f
        }

        // Fingerprint unlock ripple (0.65s crisp bloom)
        if (unlockRippleAge < 0.65f) {
            unlockRippleAge += dt
            val t = (unlockRippleAge / 0.65f).coerceIn(0f, 1f)
            unlockRipple = 1f - t
        } else {
            unlockRipple = 0f
        }

        if (!smartSenseEnabled) {
            roomDarkness += (0f - roomDarkness) * (dt * 4f).coerceAtMost(1f)
            sunlightBoost += (0f - sunlightBoost) * (dt * 4f).coerceAtMost(1f)
            nightVelvet += (0f - nightVelvet) * (dt * 4f).coerceAtMost(1f)
            return
        }

        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastClockCheckMs > 30_000L || lastClockCheckMs == 0L) {
            lastClockCheckMs = nowMs
            val cal = Calendar.getInstance()
            val mins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            // Late night window: 22:30 (1350) -> 05:30 (330)
            clockNightFactor = when {
                mins >= 1380 || mins < 300 -> 0.85f
                mins in 1350..1379 -> ((mins - 1350) / 30f) * 0.85f
                mins in 300..330 -> ((330 - mins) / 30f) * 0.85f
                else -> 0f
            }
        }

        val lux = lastLux
        val targetDark = if (lux >= 0f) {
            when {
                lux <= 4f -> 1.0f
                lux <= 18f -> 1f - (lux - 4f) / 14f
                else -> 0f
            }
        } else {
            0f
        }
        val targetSun = if (lux >= 2500f) {
            ((lux - 2500f) / 7500f).coerceIn(0f, 1f)
        } else {
            0f
        }

        val k = (dt * 2.5f).coerceAtMost(1f)
        roomDarkness += (targetDark - roomDarkness) * k
        sunlightBoost += (targetSun - sunlightBoost) * k

        // Midnight Velvet activates smoothly in dark rooms OR late night (strongest when both)
        val targetVelvet = when {
            isZenDnd -> maxOf(0.55f, maxOf(roomDarkness * 0.85f, clockNightFactor * 0.75f))
            lux >= 0f && lux > 60f -> clockNightFactor * 0.25f // bright room at night -> keep readable
            else -> maxOf(roomDarkness * 0.85f, clockNightFactor * 0.72f)
        }.coerceIn(0f, 0.90f)

        nightVelvet += (targetVelvet - nightVelvet) * (dt * 2.2f).coerceAtMost(1f)
        if (abs(nightVelvet) < 0.002f) nightVelvet = 0f
    }

    /** Returns 0..1 progress of unlock ripple (0 at start, 1 at end). */
    fun unlockProgress(): Float = (unlockRippleAge / 0.65f).coerceIn(0f, 1f)

    /** Returns 0..1 progress of charging shimmer (0 at start, 1 at end). */
    fun chargingProgress(): Float = (chargingShimmerAge / 2.2f).coerceIn(0f, 1f)

    /** Subtle OLED burn-in protection micro-shift in dp (-2.4..+2.4dp over a ~6 minute invisible Lissajous drift). */
    fun burnInShiftDpX(): Float {
        val t = (SystemClock.elapsedRealtime() % 360_000L) / 360_000.0 * Math.PI * 2.0
        return (sin(t) * 2.4).toFloat()
    }

    fun burnInShiftDpY(): Float {
        val t = (SystemClock.elapsedRealtime() % 470_000L) / 470_000.0 * Math.PI * 2.0
        return (cos(t) * 2.2).toFloat()
    }

    fun release() {
        setSensorsActive(false)
        if (thermalRegistered && powerManager != null) {
            try {
                powerManager.removeThermalStatusListener(thermalListener)
            } catch (_: Throwable) {
            }
            thermalRegistered = false
        }
    }
}
