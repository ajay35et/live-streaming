package com.zerolag.livestudio

import android.app.Application
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.util.CrashReportManager

class ZeroLagApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReportManager.install(this)
        Thread({
            CrashReportManager.captureHistoricalExitReasons(this)
        }, "ExitReasonCaptureThread").start()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        RtmpStreamEngine.getExistingInstanceOrNull()?.onTrimMemory(level)
    }
}
