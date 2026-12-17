package com.zerolag.livestudio

import android.app.Application
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.ui.theme.KuStyleRotation
import com.zerolag.livestudio.ui.theme.StyleRotationWorker
import com.zerolag.livestudio.update.AppUpdateCheckWorker
import com.zerolag.livestudio.update.AppUpdateManager
import com.zerolag.livestudio.util.CrashReportManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class ZeroLagApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReportManager.install(this)
        AppUpdateCheckWorker.schedulePeriodicCheck(this)
        AppUpdateManager.getInstance(this).checkNow()
        if (StudioPreferences(this).isStyleAutoSwitchEnabledSync()) {
            StyleRotationWorker.schedulePeriodicCheck(this)
            CoroutineScope(Dispatchers.IO).launch {
                KuStyleRotation.maybeRotate(this@ZeroLagApplication)
            }
        }
        Thread({
            CrashReportManager.captureHistoricalExitReasons(this)
        }, "ExitReasonCaptureThread").start()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        RtmpStreamEngine.getExistingInstanceOrNull()?.onTrimMemory(level)
    }
}
