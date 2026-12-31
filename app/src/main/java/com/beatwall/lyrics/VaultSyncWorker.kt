package com.beatwall.lyrics

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Battery-safe 12-hour background sync worker for BeatWall's 4K/QHD+ photo vault.
 * Ensures daily Bing UHD, Windows Spotlight, NASA, and bucket-balanced photos stay
 * fresh even on Samsung One UI when the app hasn't been opened.
 */
class VaultSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        return try {
            val vault = PhotoVaultManager.getInstance(applicationContext)
            val ok = vault.syncBlockingForWorker()
            com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(
                applicationContext,
                "VAULT_SYNC",
                "ok=$ok ${vault.lastSyncDetail}",
                channel = com.beatwall.lyrics.spotify.DiagChannel.WALLPAPER
            )
            // BeatWall v31.9: Quietly pre-warm BeatFlow for the current slot while network & battery are healthy
            try {
                com.beatwall.lyrics.spotify.SpotifyMoodEngine.scheduleBackgroundPreWarm(applicationContext, delayMs = 0L)
            } catch (_: Throwable) {}
            if (ok) Result.success() else Result.retry()
        } catch (e: Throwable) {
            com.beatwall.lyrics.spotify.DriveDiagnosticsLog.record(
                applicationContext,
                "VAULT_SYNC",
                "ok=false err=${e.javaClass.simpleName}",
                channel = com.beatwall.lyrics.spotify.DiagChannel.WALLPAPER
            )
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "beatwall_vault_sync_12h"

        fun schedulePeriodicSync(context: Context) {
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
                val req = PeriodicWorkRequestBuilder<VaultSyncWorker>(6, TimeUnit.HOURS)
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    req
                )
            } catch (_: Throwable) {
            }
        }
    }
}
