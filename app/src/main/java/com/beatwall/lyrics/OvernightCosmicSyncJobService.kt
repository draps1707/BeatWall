package com.beatwall.lyrics

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * BeatWall v15.2 — Chained Overnight One-Shot JobScheduler (Charging + Unmetered Wi-Fi)
 *
 * Replaces setPeriodic(22h) (which skipped the first night) with a reliable one-shot job
 * targeting 1:30 AM. If Android's 10-minute JobScheduler window approaches before the 15 GB
 * vault is filled, it cleanly chains another 7.5-minute pass until complete, then schedules
 * itself for the next night at 1:30 AM.
 */
class OvernightCosmicSyncJobService : JobService() {

    companion object {
        private const val JOB_ID = 15201
        private const val PREFS_NAME = "beatwall_cinema_v15"
        private const val KEY_NEXT_SCHEDULED_MS = "next_overnight_sync_ms"

        fun scheduleNextOvernight(context: Context, forceReschedule: Boolean = false) {
            try {
                val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                if (!forceReschedule && js.getPendingJob(JOB_ID) != null) return

                val now = Calendar.getInstance()
                val target = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 1)
                    set(Calendar.MINUTE, 30)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                    if (!after(now)) {
                        add(Calendar.DAY_OF_YEAR, 1)
                    }
                }
                val delayMs = (target.timeInMillis - now.timeInMillis).coerceAtLeast(60_000L)
                scheduleWithDelay(context, js, delayMs, target.timeInMillis)
            } catch (_: Throwable) {
            }
        }

        private fun scheduleChainContinuation(context: Context) {
            try {
                val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                val delayMs = 60_000L
                scheduleWithDelay(context, js, delayMs, System.currentTimeMillis() + delayMs)
            } catch (_: Throwable) {
            }
        }

        private fun scheduleWithDelay(context: Context, js: JobScheduler, delayMs: Long, targetMs: Long) {
            val comp = ComponentName(context.applicationContext, OvernightCosmicSyncJobService::class.java)
            val info = JobInfo.Builder(JOB_ID, comp)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresCharging(true)
                .setMinimumLatency(delayMs)
                .setPersisted(true)
                .build()
            js.schedule(info)
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putLong(KEY_NEXT_SCHEDULED_MS, targetMs).apply()
        }

        fun nextScheduledLabel(context: Context): String {
            val ms = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getLong(KEY_NEXT_SCHEDULED_MS, 0L)
            if (ms <= System.currentTimeMillis()) return "Next sync: Tonight 1:30 AM (Charging + Wi-Fi)"
            val fmt = SimpleDateFormat("dd MMM, h:mm a", Locale.getDefault())
            return "Next sync: ${fmt.format(Date(ms))} (Charging + Wi-Fi)"
        }

        // Backward-compatible alias
        fun schedule(context: Context) = scheduleNextOvernight(context, forceReschedule = false)
    }

    private val worker = Executors.newSingleThreadExecutor()

    override fun onStartJob(params: JobParameters?): Boolean {
        worker.execute {
            var moreWorkNeeded = false
            try {
                NasaCosmicAssetManager.getInstance(applicationContext).ensureSyncedAsync(forceLiveRefresh = true)
                moreWorkNeeded = CosmicVideoVaultManager.getInstance(applicationContext)
                    .runOvernightChunkBlocking(maxDurationMs = 7L * 60L * 1000L + 30_000L)
            } catch (_: Throwable) {
            } finally {
                val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                val stillOvernight = (hour >= 23 || hour < 6)
                if (moreWorkNeeded && stillOvernight) {
                    scheduleChainContinuation(applicationContext)
                } else {
                    scheduleNextOvernight(applicationContext, forceReschedule = true)
                }
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        CosmicVideoVaultManager.getInstance(applicationContext).cancelSync()
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (hour >= 23 || hour < 6) {
            scheduleChainContinuation(applicationContext)
        } else {
            scheduleNextOvernight(applicationContext, forceReschedule = true)
        }
        return false
    }
}
