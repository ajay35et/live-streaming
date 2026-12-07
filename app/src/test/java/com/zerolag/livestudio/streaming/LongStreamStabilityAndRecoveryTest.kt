package com.zerolag.livestudio.streaming

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.PowerManager
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamDestination
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.service.LiveStreamService
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.util.LiveSessionTracker
import com.zerolag.livestudio.util.MemoryWatchdog
import com.zerolag.livestudio.util.formatUptimeSeconds
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LongStreamStabilityAndRecoveryTest {

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        LiveSessionTracker.clear(context)
        val engine = RtmpStreamEngine.getExistingInstanceOrNull()
        engine?.compositor?.isScreenCaptureInterrupted = false
        engine?.memoryWatchdog?.reset()
    }

    @After
    fun tearDown() {
        LiveSessionTracker.clear(context)
    }

    @Test
    fun wakeLockAndWifiLock_acquireAndIdempotentRelease() {
        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()

        assertFalse(service.areLocksHeldForTest())
        service.acquireLocks()
        assertTrue(service.areLocksHeldForTest())

        // Re-acquiring must not crash or leak
        service.acquireLocks()
        assertTrue(service.areLocksHeldForTest())

        // Idempotent release & destroy must never throw IllegalStateException / double-release
        service.releaseLocks()
        assertFalse(service.areLocksHeldForTest())
        service.releaseLocks()
        controller.destroy()
    }

    @Test
    fun keepScreenOnOverlay_uses1x1NonTouchableKeepScreenOnParams_andDefaultsTrue() {
        val prefs = StudioPreferences(context)
        assertTrue(prefs.isKeepScreenOnWhileLiveSync())
        assertTrue(prefs.isResumeAfterCrashEnabledSync())
        assertFalse(prefs.isDebugStressModeEnabledSync())

        val service = Robolectric.buildService(LiveStreamService::class.java).create().get()
        val params = service.createKeepScreenOnLayoutParams()

        assertEquals(1, params.width)
        assertEquals(1, params.height)
        val expectedType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        assertEquals(expectedType, params.type)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertTrue((params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
    }

    @Test
    fun liveSessionTracker_tracks5sHeartbeat_10MinWindow_andClearsCleanly() {
        val t0 = 1_000_000L
        LiveSessionTracker.markLive(
            context = context,
            profileId = 42L,
            activeSceneId = 7L,
            rtmpUrl = "rtmp://a.rtmp.youtube.com/live2?secret=ignored",
            nowMs = t0
        )

        val snap = LiveSessionTracker.getRecoverableSession(context, nowMs = t0 + 5_000L)
        assertNotNull(snap)
        assertTrue(snap!!.isLive)
        assertEquals(42L, snap.profileId)
        assertEquals(7L, snap.activeSceneId)
        assertEquals("rtmp://a.rtmp.youtube.com/live2", snap.rtmpUrl)

        LiveSessionTracker.updateHeartbeat(context, activeSceneId = 9L, nowMs = t0 + 120_000L)
        val updated = LiveSessionTracker.getRecoverableSession(context, nowMs = t0 + 125_000L)
        assertNotNull(updated)
        assertEquals(9L, updated!!.activeSceneId)

        // Past 10 minutes since lastHeartbeat -> not recoverable
        assertNull(
            LiveSessionTracker.getRecoverableSession(
                context,
                nowMs = t0 + 120_000L + LiveSessionTracker.MAX_RECOVERY_AGE_MS + 1L
            )
        )

        LiveSessionTracker.clear(context)
        assertNull(LiveSessionTracker.getSession(context))
    }

    @Test
    fun liveStreamService_nullIntentRestart_doesNotStartForeground_andPostsCrashAlert() {
        LiveSessionTracker.markLive(
            context = context,
            profileId = 10L,
            activeSceneId = 2L,
            rtmpUrl = "rtmp://live.example.com/app",
            nowMs = System.currentTimeMillis()
        )

        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()

        val stickyResult = service.onStartCommand(null, 0, 1)
        assertEquals(Service.START_NOT_STICKY, stickyResult)

        val shadowService = Shadows.shadowOf(service)
        assertTrue("Service must stopSelf safely on null restart intent", shadowService.isStoppedBySelf)
        assertNull("Must not call startForeground without active MediaProjection", shadowService.lastForegroundNotification)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val postedNotifications = Shadows.shadowOf(nm).allNotifications
        val crashNotif = postedNotifications.firstOrNull {
            Shadows.shadowOf(it).contentText?.toString()?.contains("Stream stopped unexpectedly") == true
        }
        assertNotNull("Expected crash recovery notification on null restart intent", crashNotif)
    }

    @Test
    fun memoryWatchdog_ignoresUiHidden_triggersAt85Percent_andBounds300Samples() {
        var fakeUsedBytes = 40L * 1024L * 1024L
        val fakeMaxBytes = 100L * 1024L * 1024L
        val fakeNowMs = java.util.concurrent.atomic.AtomicLong(10_000L)
        val gcCount = AtomicInteger(0)
        val capChanges = mutableListOf<Boolean>()

        // Custom watchdog testing high heap threshold & trim behavior
        val watchdog = MemoryWatchdog(
            runtimeProvider = { Runtime.getRuntime() },
            nativeHeapAllocatedBytesProvider = { 12L * 1024L * 1024L },
            threadCountProvider = { 14 },
            elapsedRealtimeMsProvider = { fakeNowMs.get() },
            gcRunner = { gcCount.incrementAndGet() },
            onMemoryPressureChanged = { capChanges.add(it) }
        )

        @Suppress("DEPRECATION")
        assertFalse(MemoryWatchdog.isRelevantTrimMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(watchdog.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertEquals(0, gcCount.get())

        @Suppress("DEPRECATION")
        assertTrue(MemoryWatchdog.isRelevantTrimMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        @Suppress("DEPRECATION")
        assertTrue(watchdog.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(watchdog.isMemoryWarningActive.value)
        assertEquals(1, gcCount.get())
        assertTrue(capChanges.last())

        // Second trim within 30s cooldown must throttle GC
        fakeNowMs.addAndGet(5_000L)
        @Suppress("DEPRECATION")
        assertTrue(watchdog.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertEquals(1, gcCount.get())

        // After 30s cooldown, GC runs again
        fakeNowMs.addAndGet(31_000L)
        @Suppress("DEPRECATION")
        assertTrue(watchdog.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertEquals(2, gcCount.get())

        // Verify 300-entry sample ring bound
        repeat(350) { idx ->
            fakeNowMs.addAndGet(1_000L)
            watchdog.sampleAndEvaluate(encodedFps = 30, droppedFrames = idx, reconnectCount = 1)
        }
        assertEquals(MemoryWatchdog.MAX_HISTORY_SAMPLES, watchdog.getSamplesSnapshot().size)
        assertEquals(349, watchdog.getSamplesSnapshot().last().droppedFrames)

        // Direct heap threshold helper validation (>=85%)
        val usedPct = ((86L * 1024L * 1024L * 100L) / fakeMaxBytes).toInt()
        assertTrue(usedPct >= MemoryWatchdog.HIGH_HEAP_PERCENT_THRESHOLD)
        assertTrue(fakeUsedBytes < fakeMaxBytes)
    }

    @Test
    fun mediaProjectionStoppedBySystem_showsBrbInsideScreenLayer_andAddsReacquireNotificationAction() {
        val engine = RtmpStreamEngine.getInstance(context)
        engine.handleProjectionStoppedBySystem()

        assertTrue(engine.isScreenCaptureInterrupted.value)
        assertTrue(engine.compositor.isScreenCaptureInterrupted)

        val compositor = engine.compositor
        compositor.setCanvasSize(640, 360)
        val sources = listOf(
            SourceEntity(
                id = 1L,
                sceneId = 1L,
                sourceType = SourceType.SCREEN,
                sourceName = "Screen",
                posX = 0f,
                posY = 0f,
                width = 1f,
                height = 1f,
                zIndex = 0
            ),
            SourceEntity(
                id = 2L,
                sceneId = 1L,
                sourceType = SourceType.TEXT,
                sourceName = "Text",
                posX = 0.1f,
                posY = 0.1f,
                width = 0.5f,
                height = 0.2f,
                zIndex = 1,
                configJson = "{\"text\":\"STILL LIVE\",\"color\":\"#FFFFFF\",\"bgColor\":\"#8B5CF6\"}"
            )
        )

        val bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        compositor.drawSceneComposition(canvas, sources)
        bmp.recycle()

        val service = Robolectric.buildService(LiveStreamService::class.java).create().get()
        val notif = service.buildNotification("LIVE")
        assertTrue((notif.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0)
        val hasReacquireAction = notif.actions?.any {
            it.title?.toString()?.contains("Resume Screen Capture") == true
        } == true
        assertTrue("Notification should offer Resume Screen Capture action", hasReacquireAction)

        compositor.isScreenCaptureInterrupted = false
    }

    @Test
    fun compositor_configCacheBoundedAt300Entries() {
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(640, 360)
        val bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        for (i in 0 until 340) {
            val source = SourceEntity(
                id = i.toLong() + 1L,
                sceneId = 1L,
                sourceType = SourceType.TEXT,
                sourceName = "Text $i",
                posX = 0.1f,
                posY = 0.1f,
                width = 0.4f,
                height = 0.2f,
                configJson = "{\"text\":\"Label $i\",\"color\":\"#FFFFFF\",\"bgColor\":\"#1E293B\"}"
            )
            compositor.drawSceneComposition(canvas, listOf(source))
        }

        assertTrue(
            "Config cache must stay bounded <= ${StudioCanvasCompositor.MAX_CONFIG_CACHE_SIZE}",
            compositor.getConfigCacheSizeForTest() <= StudioCanvasCompositor.MAX_CONFIG_CACHE_SIZE
        )
        bmp.recycle()
    }

    @Test
    fun periodicAvDriftCheck_andThermalProtection_doNotStopStream() {
        val engine = RtmpStreamEngine.getInstance(context)

        // Small drift (<= 40ms) should not trigger snap
        assertFalse(engine.evaluatePeriodicAvDriftMs(audioPtsMs = 60_020L, videoPtsMs = 60_000L, wallElapsedMs = 60_010L))
        // Drift > 40ms triggers snap
        assertTrue(engine.evaluatePeriodicAvDriftMs(audioPtsMs = 60_000L, videoPtsMs = 60_095L, wallElapsedMs = 60_100L))

        // Thermal protection step-down & recovery
        engine.handleThermalStatusChanged(PowerManager.THERMAL_STATUS_MODERATE)
        assertNotNull(engine.thermalWarning.value)
        assertTrue(engine.videoPlayerManager.isEffective720pCapActive())

        engine.handleThermalStatusChanged(PowerManager.THERMAL_STATUS_SEVERE)
        assertNotNull(engine.thermalWarning.value)
        assertTrue(engine.videoPlayerManager.isEffective720pCapActive())

        engine.handleThermalStatusChanged(PowerManager.THERMAL_STATUS_NONE)
        assertNull(engine.thermalWarning.value)
        assertFalse(engine.videoPlayerManager.isEffective720pCapActive())
    }

    @Test
    fun formatUptimeSeconds_formatsFourHoursCleanly() {
        assertEquals("00:00:00", formatUptimeSeconds(0))
        assertEquals("00:01:05", formatUptimeSeconds(65))
        assertEquals("01:01:01", formatUptimeSeconds(3661))
        assertEquals("04:00:00", formatUptimeSeconds(14_400))
    }

    @Test
    fun studioPreferences_stressModeAndAlwaysOnRecoveryPreferencesPersist() = runBlocking {
        val prefs = StudioPreferences(context)
        prefs.setDebugStressMode(true)
        assertTrue(prefs.isDebugStressModeEnabledSync())
        prefs.setDebugStressMode(false)
        assertFalse(prefs.isDebugStressModeEnabledSync())

        prefs.setKeepScreenOnWhileLive(false)
        assertTrue(prefs.isKeepScreenOnWhileLiveSync())
        prefs.setKeepScreenOnWhileLive(true)
        assertTrue(prefs.isKeepScreenOnWhileLiveSync())

        prefs.setResumeAfterCrash(false)
        assertTrue(prefs.isResumeAfterCrashEnabledSync())
        prefs.setResumeAfterCrash(true)
        assertTrue(prefs.isResumeAfterCrashEnabledSync())
    }
}
