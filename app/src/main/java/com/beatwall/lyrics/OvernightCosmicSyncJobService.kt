package com.beatwall.lyrics

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.Executors

/**
 * BeatWall v15.1 — Overnight Charging + Wi-Fi 15 GB Space Cinema Sync Job
 *
 * Scheduled via Android's native JobScheduler with:
 *   - requiresCharging = true (never touches daytime battery)
 *   - NETWORK_TYPE_UNMETERED (0 bytes ever on 4G/5G mobile data)
 *   - persisted = true (survives phone reboots)
 * Safely swaps out yesterday's unpinned videos only after new 4K clips succeed.
 */
class OvernightCosmicSyncJobService : JobService() {

    companion object {
        private const val JOB_ID = 15101
        private const val INTERVAL_MS = 22L * 60L * 60L * 1000L

        fun schedule(context: Context) {
            try {
                val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                if (js.getPendingJob(JOB_ID) != null) return
                val comp = ComponentName(context.applicationContext, OvernightCosmicSyncJobService::class.java)
                val info = JobInfo.Builder(JOB_ID, comp)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    .setRequiresCharging(true)
                    .setPeriodic(INTERVAL_MS)
                    .setPersisted(true)
                    .build()
                js.schedule(info)
            } catch (_: Throwable) {
            }
        }
    }

    private val worker = Executors.newSingleThreadExecutor()

    override fun onStartJob(params: JobParameters?): Boolean {
        worker.execute {
            try {
                NasaCosmicAssetManager.getInstance(applicationContext).ensureSyncedAsync(forceLiveRefresh = true)
                CosmicVideoVaultManager.getInstance(applicationContext).runOvernightFreshSyncBlocking()
            } catch (_: Throwable) {
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        CosmicVideoVaultManager.getInstance(applicationContext).cancelSync()
        return true
    }
}
