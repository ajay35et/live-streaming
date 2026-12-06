package com.zerolag.livestudio.update

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import java.util.concurrent.TimeUnit

class AppUpdateCheckWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val isLive = RtmpStreamEngine.getExistingInstanceOrNull()?.isSessionLive() == true
            AppUpdateManager.getInstance(applicationContext).checkForUpdates(
                fromBackground = true,
                isStreamActive = isLive
            )
            Result.success()
        } catch (_: Throwable) {
            Result.success()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "ku_live_app_update_check"

        fun schedulePeriodicCheck(context: Context) {
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val request = PeriodicWorkRequestBuilder<AppUpdateCheckWorker>(
                    6,
                    TimeUnit.HOURS
                )
                    .setConstraints(constraints)
                    .build()

                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            } catch (_: Throwable) {
                // Ignore cleanly in test or restricted environments
            }
        }
    }
}
