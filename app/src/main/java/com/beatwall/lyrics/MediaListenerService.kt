package com.beatwall.lyrics

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService

class MediaListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        isBoundNow = true
        com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(
            applicationContext,
            "NLS_BIND",
            "connected=true",
            channel = com.beatwall.lyrics.spotify.DiagChannel.LYRICS
        )
        MediaSessionTracker.getInstance(applicationContext).onListenerConnected()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isBoundNow = false
        MediaSessionTracker.getInstance(applicationContext).onListenerDisconnected()
        com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(
            applicationContext,
            "NLS_BIND",
            "connected=false rebindRequested=true",
            channel = com.beatwall.lyrics.spotify.DiagChannel.LYRICS
        )
        // BeatWall v25.3 — Auto-rebind immediately if Samsung One UI memory trim disconnects the listener
        requestRebindSafe(applicationContext)
    }

    companion object {
        @Volatile var isBoundNow: Boolean = false

        fun componentName(context: Context): ComponentName =
            ComponentName(context, MediaListenerService::class.java)

        fun isEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val target = componentName(context)
            return flat.split(':').any { ComponentName.unflattenFromString(it) == target }
        }

        fun requestRebindSafe(context: Context) {
            try {
                if (isEnabled(context)) {
                    requestRebind(componentName(context))
                }
            } catch (_: Exception) {
            }
        }
    }
}
