package com.zerolag.livestudio.streaming

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.compose.runtime.Immutable
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.capture.BrowserLayerManager
import com.zerolag.livestudio.data.backup.BackupAppSettings
import com.zerolag.livestudio.data.backup.BackupExportResult
import com.zerolag.livestudio.data.backup.BackupImportResult
import com.zerolag.livestudio.data.backup.BackupProfileSettings
import com.zerolag.livestudio.data.backup.BackupSceneItem
import com.zerolag.livestudio.data.backup.BackupSourceItem
import com.zerolag.livestudio.data.backup.ParsedBackup
import com.zerolag.livestudio.data.models.IntroSettingsEntity
import com.zerolag.livestudio.data.models.ReconnectStatus
import com.zerolag.livestudio.data.models.SceneEntity
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.models.StreamDiagnostics
import com.zerolag.livestudio.data.models.StreamHistoryEntity
import com.zerolag.livestudio.data.models.StreamMetrics
import com.zerolag.livestudio.data.models.StreamProfileEntity
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.streaming.service.RemoteControlServer
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.ui.screens.LayerDraft
import com.zerolag.livestudio.util.MemorySample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TelemetryThrottlingAndUiTest {

    @Test
    fun `RtmpClient throttles high-frequency diagnostics updates to 500ms while preserving accumulated counts`() {
        var nowMs = 1_000L
        val client = RtmpClient(elapsedRealtimeNanosProvider = { nowMs * 1_000_000L })

        // First call at t=1000ms (>= 500ms since lastDiagnosticsEmitMs=0) emits immediately.
        client.recordCapturedFrame(
            isVirtualDisplayCreated = true,
            callbackCount = 1L,
            lastCapturedTimeMs = nowMs,
            capturedFps = 30,
            blackCount = 0L
        )
        assertEquals(1L, client.diagnostics.value.capturedFrames)

        // Rapid frame burst inside 500ms window does NOT spam StateFlow emissions.
        for (i in 2L..25L) {
            nowMs += 16L
            client.recordCapturedFrame(
                isVirtualDisplayCreated = true,
                callbackCount = i,
                lastCapturedTimeMs = nowMs,
                capturedFps = 60,
                blackCount = 0L
            )
        }
        assertEquals(1L, client.diagnostics.value.capturedFrames)

        // Flushing exposes all accumulated frame updates.
        client.flushDiagnosticsForTest()
        assertEquals(25L, client.diagnostics.value.capturedFrames)
        assertEquals(25L, client.diagnostics.value.imageReaderCallbackCount)

        // Once >= 500ms has elapsed since last emit (t=1000 -> t=1520), next frame emits immediately.
        nowMs = 1_520L
        client.recordCapturedFrame(
            isVirtualDisplayCreated = true,
            callbackCount = 26L,
            lastCapturedTimeMs = nowMs,
            capturedFps = 60,
            blackCount = 0L
        )
        assertEquals(26L, client.diagnostics.value.capturedFrames)
    }

    @Test
    fun `BrowserLayerManager throttles non-forced frame-loop stats while allowing structural updates immediately`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val compositor = StudioCanvasCompositor(context)
        var nowMs = 10_000L
        val mgr = BrowserLayerManager(
            context = context,
            compositor = compositor,
            canDrawOverlaysChecker = { false },
            clockMs = { nowMs }
        )
        try {
            val source = SourceEntity(
                id = 77L,
                sceneId = 1L,
                sourceType = SourceType.BROWSER,
                sourceName = "Overlay",
                configJson = BrowserLayerManager.buildConfigJson(
                    url = "https://streamelements.com/overlay/test",
                    renderMode = BrowserLayerManager.RenderMode.COMPATIBLE
                )
            )
            mgr.syncSources(listOf(source))
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val holder = mgr.getHolderForTest(77L)!!
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.RED)
            }

            // Force an initial stats emit inside active window at t=10_000ms via updateStreamFps.
            mgr.updateStreamFps(60)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(60, mgr.layerStats.value[77L]?.targetFps)

            // Feed frames inside 500ms window with changing drawMs -> StateFlow stays throttled.
            nowMs = 10_100L
            mgr.processCapturedBitmap(holder, bmp, drawMs = 12f, nowMs = nowMs)
            nowMs = 10_200L
            mgr.processCapturedBitmap(holder, bmp, drawMs = 45f, nowMs = nowMs)
            val statsDuringWindow = mgr.layerStats.value[77L]!!
            assertEquals(0, statsDuringWindow.avgDrawMs)

            // Past 500ms threshold -> next frame-loop capture publishes updated avgDrawMs.
            nowMs = 10_600L
            mgr.processCapturedBitmap(holder, bmp, drawMs = 45f, nowMs = nowMs)
            assertTrue(mgr.layerStats.value[77L]!!.avgDrawMs > 0)

            // Structural update (targetFps change) emits immediately regardless of 500ms window.
            nowMs = 10_620L
            mgr.updateStreamFps(30)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(30, mgr.layerStats.value[77L]?.targetFps)
        } finally {
            mgr.releaseAll()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `baseline-prof txt exists with Compose and ZeroLag Live Studio rules`() {
        val candidates = listOf(
            File("src/main/baseline-prof.txt"),
            File("app/src/main/baseline-prof.txt")
        )
        val profileFile = candidates.firstOrNull { it.exists() }
            ?: error("baseline-prof.txt not found in ${candidates.map { it.absolutePath }}")

        val content = profileFile.readText()
        assertTrue(content.contains("Lcom/example/MainActivity;"))
        assertTrue(content.contains("Lcom/zerolag/livestudio/ui/screens/**"))
        assertTrue(content.contains("Lcom/zerolag/livestudio/ui/navigation/**"))
        assertTrue(content.contains("Landroidx/compose/runtime/**"))
        assertTrue(content.contains("Landroidx/compose/foundation/**"))
        assertTrue(content.contains("Landroidx/compose/material3/**"))
    }

    @Test
    fun `Compose UI models and state classes are marked Immutable`() {
        val modelClasses = listOf(
            ReconnectStatus::class.java,
            StreamDiagnostics::class.java,
            StreamMetrics::class.java,
            SceneEntity::class.java,
            SourceEntity::class.java,
            StreamProfileEntity::class.java,
            IntroSettingsEntity::class.java,
            StreamHistoryEntity::class.java,
            BackupSourceItem::class.java,
            BackupSceneItem::class.java,
            BackupProfileSettings::class.java,
            BackupAppSettings::class.java,
            ParsedBackup::class.java,
            BackupExportResult::class.java,
            BackupImportResult::class.java,
            LayerDraft::class.java,
            MemorySample::class.java,
            BrowserLayerManager.AlphaInspectionResult::class.java,
            BrowserLayerManager.BrowserLayerConfig::class.java,
            BrowserLayerManager.BrowserLayerStats::class.java,
            StudioCanvasCompositor.OverlayCaptureDiagnostics::class.java,
            RemoteControlServer.AuthAttemptState::class.java,
            RemoteControlServer.RemoteServerStatus::class.java
        )
        modelClasses.forEach { clazz ->
            val resourcePath = "${clazz.name.replace('.', '/')}.class"
            val classBytes = clazz.classLoader?.getResourceAsStream(resourcePath)?.use { it.readBytes() }
                ?: error("Missing compiled class bytes for ${clazz.name}")
            val hasImmutableBinaryAnnotation =
                String(classBytes, Charsets.UTF_8).contains("Landroidx/compose/runtime/Immutable;")
            assertTrue(
                "${clazz.simpleName} must be annotated with @Immutable",
                hasImmutableBinaryAnnotation
            )
        }
    }
}
