package com.zerolag.livestudio.ui.theme

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.zerolag.livestudio.data.preferences.StudioPreferences
import java.util.concurrent.TimeUnit

class StyleRotationWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val prefs = StudioPreferences(applicationContext)
            if (prefs.isStyleAutoSwitchEnabledSync()) {
                KuStyleRotation.maybeRotate(
                    context = applicationContext,
                    isStreamLive = KuStyleRotation.isStreamCurrentlyLive()
                )
            }
            Result.success()
        } catch (_: Throwable) {
            Result.success()
        }
    }

    companion object {
        internal const val UNIQUE_WORK_NAME = "ku_live_style_rotation"

        fun schedulePeriodicCheck(context: Context) {
            try {
                val request = PeriodicWorkRequestBuilder<StyleRotationWorker>(
                    24,
                    TimeUnit.HOURS
                ).build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            } catch (_: Throwable) {
                // Ignore cleanly in test or restricted environments
            }
        }

        fun cancelPeriodicCheck(context: Context) {
            try {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
            } catch (_: Throwable) {
                // Ignore cleanly in test or restricted environments
            }
        }
    }
}
