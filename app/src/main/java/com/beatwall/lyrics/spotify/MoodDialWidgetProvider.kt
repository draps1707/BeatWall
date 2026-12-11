package com.beatwall.lyrics.spotify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import android.widget.Toast
import com.beatwall.lyrics.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MoodDialWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (widgetId in appWidgetIds) {
            updateWidget(context, appWidgetManager, widgetId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_MOOD_TAP) {
            val preset = MoodPreset.fromId(intent.getStringExtra(EXTRA_MOOD_ID))
            val pending = goAsync()
            val appCtx = context.applicationContext
            val mainHandler = Handler(Looper.getMainLooper())
            mainHandler.post {
                Toast.makeText(appCtx, "Rolling 9-Axis ${preset.shortLabel}...", Toast.LENGTH_SHORT).show()
            }
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    val res = SpotifyMoodEngine.triggerMood(appCtx, preset)
                    mainHandler.post {
                        Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show()
                    }
                    refreshAllWidgets(appCtx)
                } finally {
                    pending.finish()
                }
            }
        }
    }

    companion object {
        const val ACTION_MOOD_TAP = "com.beatwall.lyrics.ACTION_MOOD_DIAL_TAP"
        const val EXTRA_MOOD_ID = "mood_id"

        fun refreshAllWidgets(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, MoodDialWidgetProvider::class.java))
            for (id in ids) updateWidget(context, mgr, id)
        }

        private fun updateWidget(context: Context, mgr: AppWidgetManager, widgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_mood_dial)
            views.setTextViewText(R.id.txtWidgetAutoSub, MoodDialMatrix.getLiveWidgetSubtitle(context))

            bindTap(context, views, R.id.btnWidgetAuto, MoodPreset.AUTO_PILOT, 100)
            bindTap(context, views, R.id.btnWidgetSacred, MoodPreset.SACRED_STILL, 101)
            bindTap(context, views, R.id.btnWidgetClassical, MoodPreset.STRINGS_SYMPHONIES, 102)
            bindTap(context, views, R.id.btnWidgetRoots, MoodPreset.ROOTS_SOIL, 103)
            bindTap(context, views, R.id.btnWidgetMehfil, MoodPreset.VELVET_MEHFIL, 104)
            bindTap(context, views, R.id.btnWidgetVintage, MoodPreset.TIME_MACHINE, 105)
            bindTap(context, views, R.id.btnWidgetExplorer, MoodPreset.BLIND_EXPLORER, 106)

            mgr.updateAppWidget(widgetId, views)
        }

        private fun bindTap(context: Context, views: RemoteViews, viewId: Int, preset: MoodPreset, reqCode: Int) {
            val intent = Intent(context, MoodDialWidgetProvider::class.java).apply {
                action = ACTION_MOOD_TAP
                putExtra(EXTRA_MOOD_ID, preset.id)
            }
            val pi = PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(viewId, pi)
        }
    }
}
