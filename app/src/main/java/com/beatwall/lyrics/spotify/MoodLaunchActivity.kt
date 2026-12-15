package com.beatwall.lyrics.spotify

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * BeatWall v22.6+ — Zero-UI Transparent Mood & Radio Launch Trampoline
 *
 * Android 14/15 (targetSdk 35) silently blocks startActivity() from BroadcastReceivers
 * (like AppWidgetProvider). Routing YT Music mood & radio taps through this invisible,
 * zero-animation Activity grants foreground Activity-launch privilege so YouTube Music
 * direct watch+radio URIs always auto-play.
 */
class MoodLaunchActivity : Activity() {

    private val scope get() = SpotifyMoodEngine.appIoScope

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        suppressTransitions()

        val appCtx = applicationContext
        val actionType = intent?.getStringExtra(MoodDialWidgetProvider.EXTRA_ACTION_TYPE)
        val mainHandler = Handler(Looper.getMainLooper())

        if (actionType == MoodDialWidgetProvider.ACTION_TYPE_RADIO) {
            MoodDialWidgetProvider.refreshAllWidgets(appCtx, statusOverride = "Seeding Radio ∞...")
            scope.launch {
                try {
                    val res = SpotifyMoodEngine.triggerMoreLikeThis(this@MoodLaunchActivity)
                    mainHandler.post {
                        Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show()
                    }
                    MoodDialWidgetProvider.refreshAllWidgets(appCtx)
                } catch (_: Throwable) {
                    mainHandler.post {
                        Toast.makeText(appCtx, "Couldn't seed Radio ∞ — tap again", Toast.LENGTH_SHORT).show()
                    }
                    MoodDialWidgetProvider.refreshAllWidgets(appCtx)
                } finally {
                    finishCleanly(mainHandler)
                }
            }
            return
        }

        val preset = MoodPreset.fromId(intent?.getStringExtra(MoodDialWidgetProvider.EXTRA_MOOD_ID))
        SpotifyPrefsStore.setActiveMoodId(appCtx, preset.id)
        MoodDialWidgetProvider.refreshAllWidgets(appCtx, statusOverride = "Rolling ${preset.shortLabel}...")

        scope.launch {
            try {
                val res = SpotifyMoodEngine.triggerMood(this@MoodLaunchActivity, preset)
                mainHandler.post {
                    Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show()
                }
                MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            } catch (_: Throwable) {
                mainHandler.post {
                    Toast.makeText(appCtx, "Couldn't roll ${preset.shortLabel} — tap again", Toast.LENGTH_SHORT).show()
                }
                MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            } finally {
                finishCleanly(mainHandler)
            }
        }
    }

    private fun finishCleanly(mainHandler: Handler) {
        mainHandler.post {
            if (!isFinishing && !isDestroyed) {
                finish()
                suppressCloseTransition()
            }
        }
    }

    private fun suppressTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun suppressCloseTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
