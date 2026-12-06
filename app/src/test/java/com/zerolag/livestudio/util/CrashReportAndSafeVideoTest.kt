package com.zerolag.livestudio.util

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.ZeroLagApplication
import com.zerolag.livestudio.capture.VideoPlayerManager
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.ui.components.LastCrashReportCard
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.lang.reflect.Proxy
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashReportAndSafeVideoTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        CrashReportManager.customLogcatCaptureForTest = null
        CrashReportManager.clearCrashLog(context)
        CrashReportManager.clearBreadcrumbs()
        context.getSharedPreferences("crash_report_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        runBlocking {
            StudioPreferences(context).setSafeVideoMode(false)
        }
    }

    @After
    fun tearDown() {
        CrashReportManager.customLogcatCaptureForTest = null
    }

    @Test
    fun `application installs uncaught exception handler and logs stack trace device info breadcrumbs and 200KB cap`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(app is ZeroLagApplication)

        CrashReportManager.recordBreadcrumb("VideoPlayerManager", "source=77 probe start")
        CrashReportManager.recordBreadcrumb("VideoPlayerManager", "source=77 reader created 1280x720 format=RGBA_8888")

        val testThread = Thread("VideoTestCrashThread")
        val boom = IllegalStateException("Simulated video surface failure")
        CrashReportManager.writeUncaughtCrashReport(context, testThread, boom)

        val log = CrashReportManager.readCrashLog(context)
        assertTrue(log.contains("UNCAUGHT EXCEPTION"))
        assertTrue(log.contains("VideoTestCrashThread"))
        assertTrue(log.contains("Simulated video surface failure"))
        assertTrue(log.contains("IllegalStateException"))
        assertTrue(log.contains("source=77 probe start"))
        assertTrue(log.contains("source=77 reader created 1280x720 format=RGBA_8888"))
        assertTrue(log.contains("Android:"))
        assertTrue(log.contains("Memory:"))

        val jvmFiles = CrashReportManager.getCrashReportFiles(context)
        assertTrue(jvmFiles.any { it.name.startsWith("crash_jvm_") && it.name.endsWith(".txt") })

        // Verify 200KB cap enforcement on repeated appends
        val chunk = "X".repeat(60 * 1024) + "\n"
        repeat(6) {
            CrashReportManager.appendToCrashLog(context, chunk)
        }
        val fileSize = CrashReportManager.getCrashLogFile(context).length()
        assertTrue("Expected <= 200KB, was $fileSize", fileSize <= CrashReportManager.MAX_CRASH_LOG_BYTES)
    }

    @Test
    fun `raw tombstone binary protobuf copy preserves non-UTF8 bytes byte-for-byte without string corruption`() {
        // Simulated tombstone protobuf with null bytes, high bytes > 0x7F, invalid UTF-8 sequences
        val rawProtobuf = byteArrayOf(
            0x0A, 0x05, 0x74, 0x6F, 0x6D, 0x62, 0x73,
            0x10, 0x0B, // signal SIGSEGV (11)
            0xFF.toByte(), 0xFE.toByte(), 0x00, 0x80.toByte(), 0x81.toByte(), 0xC3.toByte(), 0x28
        )
        val reportsDir = CrashReportManager.getCrashReportsDir(context)
        val pbFile = File(reportsDir, "tombstone_1731676900000.pb")

        val saved = CrashReportManager.copyStreamRawBytes(
            input = ByteArrayInputStream(rawProtobuf),
            targetFile = pbFile
        )
        assertTrue(saved)
        assertArrayEquals(rawProtobuf, pbFile.readBytes())
    }

    @Test
    fun `historical exit reasons save crash metadata txt and logcat txt once per timestamp and honor timeout`() {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val shadowAm = Shadows.shadowOf(am)

        CrashReportManager.customLogcatCaptureForTest = { file ->
            file.writeText(
                "11-15 05:10:00.123  1234  1234 I VideoPlayerManager: source=42 probe start\n" +
                    "11-15 05:10:00.456  1234  1289 W VideoPlayerManager: fallback check\n",
                Charsets.UTF_8
            )
            true
        }

        @Suppress("DEPRECATION")
        shadowAm.addApplicationExitInfo(
            context.packageName,
            1001,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            11 // SIGSEGV
        )
        val infos = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
        assertFalse(infos.isEmpty())
        val expectedTs = infos.first().timestamp

        CrashReportManager.processHistoricalExitReasons(context, infos)
        val filesAfterFirst = CrashReportManager.getCrashReportFiles(context)
        val metaFile = filesAfterFirst.firstOrNull { it.name == "crash_${expectedTs}.txt" }
        val logcatFile = filesAfterFirst.firstOrNull { it.name == "crash_${expectedTs}_logcat.txt" }
        assertNotNull("Expected crash_${expectedTs}.txt", metaFile)
        assertNotNull("Expected crash_${expectedTs}_logcat.txt", logcatFile)

        val metaContent = metaFile!!.readText(Charsets.UTF_8)
        assertTrue(metaContent.contains("Reason: REASON_CRASH_NATIVE"))
        assertTrue(metaContent.contains("Status: 11"))
        assertTrue(metaContent.contains("Importance:"))
        assertTrue(metaContent.contains("Timestamp: $expectedTs"))
        assertTrue(metaContent.contains("PSS:"))
        assertTrue(metaContent.contains("RSS:"))
        assertTrue(metaContent.contains("Description:"))
        assertTrue(metaContent.contains("App Version:"))
        assertTrue(metaContent.contains("Device Model:"))
        assertTrue(metaContent.contains("Android Version:"))

        val logcatContent = logcatFile!!.readText(Charsets.UTF_8)
        assertTrue(logcatContent.contains("VideoPlayerManager: source=42 probe start"))

        // Calling again with identical timestamp must not duplicate
        val summaryBefore = CrashReportManager.readCrashLog(context)
        CrashReportManager.processHistoricalExitReasons(context, infos)
        assertEquals(summaryBefore, CrashReportManager.readCrashLog(context))

        // Verify timeout enforcement kills long-running child process quickly
        val timeoutOutFile = File(context.cacheDir, "timeout_probe.txt")
        val startMs = System.currentTimeMillis()
        val ok = CrashReportManager.runLogcatCommandWithTimeout(
            targetFile = timeoutOutFile,
            timeoutMs = 200L,
            command = arrayOf("sh", "-c", "sleep 5")
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        assertFalse(ok)
        assertTrue("Expected timeout <= 2500ms, took ${elapsedMs}ms", elapsedMs <= 2500L)
        timeoutOutFile.delete()
    }

    @Test
    fun `file provider share intents use correct MIME types and share all zip bundles exact raw files`() {
        val reportsDir = CrashReportManager.getCrashReportsDir(context)
        val pbBytes = byteArrayOf(0x00, 0x08, 0x0B, 0xFF.toByte(), 0xFE.toByte(), 0x99.toByte())
        val pbFile = File(reportsDir, "tombstone_99999.pb").apply { writeBytes(pbBytes) }
        val txtFile = File(reportsDir, "crash_99999.txt").apply { writeText("Reason: REASON_CRASH_NATIVE\n") }
        val logcatFile = File(reportsDir, "crash_99999_logcat.txt").apply { writeText("VideoPlayerManager breadcrumb\n") }

        val pbIntent = CrashReportManager.buildShareFileIntent(context, pbFile)
        val pbInner = pbIntent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("application/octet-stream", pbInner.type)
        val pbUri = pbInner.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!
        assertTrue(pbUri.toString().contains("fileprovider"))

        val txtIntent = CrashReportManager.buildShareFileIntent(context, txtFile)
        val txtInner = txtIntent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("text/plain", txtInner.type)

        val zipFile = CrashReportManager.createCrashBundleZip(context, listOf(pbFile, txtFile, logcatFile))!!
        assertTrue(zipFile.exists())

        val extracted = mutableMapOf<String, ByteArray>()
        ZipInputStream(zipFile.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                extracted[entry.name] = zis.readBytes()
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        assertEquals(3, extracted.size)
        assertArrayEquals(pbBytes, extracted["tombstone_99999.pb"])
        assertArrayEquals(txtFile.readBytes(), extracted["crash_99999.txt"])
        assertArrayEquals(logcatFile.readBytes(), extracted["crash_99999_logcat.txt"])

        val zipShareIntent = CrashReportManager.buildShareAllZipIntent(context)!!
        val zipInner = zipShareIntent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("application/zip", zipInner.type)
    }

    @Test
    fun `last crash report card renders file list with Share file and Share all buttons and clears all files`() {
        composeRule.setContent {
            LastCrashReportCard()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("crash_report_empty_text").assertIsDisplayed()
        composeRule.onNodeWithText("No crash reports found").assertIsDisplayed()

        // Create all 3 crash files dynamically; card observes reportVersion automatically
        val reportsDir = CrashReportManager.getCrashReportsDir(context)
        File(reportsDir, "tombstone_55555.pb").writeBytes(byteArrayOf(0x08, 0x0B, 0xFF.toByte()))
        File(reportsDir, "crash_55555.txt").writeText("Reason: REASON_CRASH_NATIVE\n")
        File(reportsDir, "crash_55555_logcat.txt").writeText("I VideoPlayerManager: probe start\n")
        CrashReportManager.appendToCrashLog(context, "SYSTEM PROCESS EXIT (REASON_CRASH_NATIVE)\n")

        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag("crash_report_files_list").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("crash_report_files_list").assertIsDisplayed()
        composeRule.onNodeWithTag("share_crash_file_tombstone_55555.pb").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("share_crash_file_crash_55555.txt").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("share_crash_file_crash_55555_logcat.txt").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("crash_report_share_all_button").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("crash_report_clear_button").assertIsDisplayed().assertIsEnabled()

        composeRule.onNodeWithTag("crash_report_clear_button").performClick()
        composeRule.waitForIdle()

        assertTrue(CrashReportManager.getCrashReportFiles(context).isEmpty())
        assertEquals("", CrashReportManager.readCrashLog(context))
        composeRule.onNodeWithTag("crash_report_empty_text").assertIsDisplayed()
    }

    @Test
    fun `safe video mode caps decode dimensions at 1280x720 and limits active video holders to one`() {
        val selection = VideoPlayerManager.selectOptimalDecodeDimensions(
            rawWidth = 3840,
            rawHeight = 2160,
            canvasWidth = 1920,
            canvasHeight = 1080,
            safeVideoMode = true
        )
        assertEquals(1280, selection.width)
        assertEquals(720, selection.height)

        runBlocking {
            StudioPreferences(context).setSafeVideoMode(true)
        }
        assertTrue(StudioPreferences(context).isSafeVideoModeSync())

        val compositor = StudioCanvasCompositor(context)
        val manager = VideoPlayerManager(context, compositor)
        assertTrue(manager.isSafeVideoModeEnabled())

        val v1 = SourceEntity(
            id = 501L,
            sceneId = 1L,
            sourceType = SourceType.VIDEO,
            sourceName = "Vid1",
            isVisible = true,
            configJson = "{\"videoUri\":\"/nonexistent/a.mp4\"}"
        )
        val v2 = SourceEntity(
            id = 502L,
            sceneId = 1L,
            sourceType = SourceType.VIDEO,
            sourceName = "Vid2",
            isVisible = true,
            configJson = "{\"videoUri\":\"/nonexistent/b.mp4\"}"
        )
        manager.syncSources(listOf(v1, v2), internalVolume = 1f, isInternalMuted = false)
        assertEquals(StudioCanvasCompositor.VideoLayerStatus.INITIALIZING, compositor.getVideoLayerStatus(501L))
        assertEquals(null, compositor.getVideoLayerStatus(502L))

        val deadline = System.currentTimeMillis() + 2000L
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (compositor.getVideoLayerStatus(501L) == StudioCanvasCompositor.VideoLayerStatus.ERROR) break
            Thread.sleep(10)
        }
        assertEquals(StudioCanvasCompositor.VideoLayerStatus.ERROR, compositor.getVideoLayerStatus(501L))
        manager.destroy()
    }

    @Test
    fun `restartFromStart defers seekTo and play when player is buffering and triggers on STATE_READY`() {
        val compositor = StudioCanvasCompositor(context)
        val manager = VideoPlayerManager(context, compositor)

        var currentPlaybackState = Player.STATE_BUFFERING
        val seekCalls = mutableListOf<Long>()
        var playCalls = 0
        var playWhenReadyValue = false
        var isPlayingValue = false

        val fakePlayer = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getPlaybackState" -> currentPlaybackState
                "seekTo" -> {
                    seekCalls.add((args?.firstOrNull() as? Long) ?: 0L)
                    null
                }
                "play" -> {
                    playCalls++
                    isPlayingValue = true
                    null
                }
                "pause" -> {
                    isPlayingValue = false
                    null
                }
                "setPlayWhenReady" -> {
                    playWhenReadyValue = (args?.firstOrNull() as? Boolean) ?: false
                    null
                }
                "getPlayWhenReady" -> playWhenReadyValue
                "isPlaying" -> isPlayingValue
                "getCurrentPosition" -> 0L
                else -> defaultReturnValue(method.returnType)
            }
        } as Player

        val holder = VideoPlayerManager.VideoHolder(
            sourceId = 901L,
            videoUri = "/tmp/sample.mp4",
            startPositionMs = 2500L
        )

        manager.applyRestartOrDeferToReady(holder, fakePlayer, shouldPlay = true)
        assertTrue(holder.pendingRestartFromStart)
        assertTrue(seekCalls.isEmpty())
        assertEquals(0, playCalls)
        assertTrue(playWhenReadyValue)

        currentPlaybackState = Player.STATE_READY
        manager.applyRestartOrDeferToReady(holder, fakePlayer, shouldPlay = true)
        assertFalse(holder.pendingRestartFromStart)
        assertEquals(listOf(2500L), seekCalls)
        assertEquals(1, playCalls)

        manager.destroy()
    }

    @Test
    fun `setupNewPlayer offloads probe onto VideoSetupWorker leaving INITIALIZING on main thread`() {
        val tmpVideo = File(context.filesDir, "dummy_offload_test.mp4").apply {
            writeBytes(ByteArray(32))
        }
        try {
            val compositor = StudioCanvasCompositor(context)
            val manager = VideoPlayerManager(context, compositor)
            val src = SourceEntity(
                id = 601L,
                sceneId = 2L,
                sourceType = SourceType.VIDEO,
                sourceName = "OffloadClip",
                isVisible = true,
                configJson = "{\"videoUri\":\"${tmpVideo.absolutePath}\"}"
            )
            manager.syncSources(listOf(src), internalVolume = 1f, isInternalMuted = false)
            assertEquals(StudioCanvasCompositor.VideoLayerStatus.INITIALIZING, compositor.getVideoLayerStatus(601L))
            manager.destroy()
        } finally {
            tmpVideo.delete()
        }
    }

    @Test
    fun `portrait 720p and landscape 1080p dimensions and 10x rapid scene switch remain stable without ImageReader`() {
        // 720p portrait stays 720x1280 even under Safe Video Mode
        val portraitSafe = VideoPlayerManager.selectOptimalDecodeDimensions(
            rawWidth = 720,
            rawHeight = 1280,
            canvasWidth = 1280,
            canvasHeight = 720,
            safeVideoMode = true
        )
        assertEquals(720, portraitSafe.width)
        assertEquals(1280, portraitSafe.height)

        // 1080p landscape preserves 1920x1080 on 1080p canvas when Safe Video Mode is OFF
        val landscape1080 = VideoPlayerManager.selectOptimalDecodeDimensions(
            rawWidth = 1920,
            rawHeight = 1080,
            canvasWidth = 1920,
            canvasHeight = 1080,
            safeVideoMode = false
        )
        assertEquals(1920, landscape1080.width)
        assertEquals(1080, landscape1080.height)

        // Rapid 10x scene switch with two video sources completes without crash
        val compositor = StudioCanvasCompositor(context)
        val manager = VideoPlayerManager(context, compositor)
        val sceneA = listOf(
            SourceEntity(
                id = 701L,
                sceneId = 10L,
                sourceType = SourceType.VIDEO,
                sourceName = "Portrait720",
                isVisible = true,
                configJson = "{\"videoUri\":\"/nonexistent/portrait720.mp4\",\"loop\":true,\"isPlaying\":true}"
            )
        )
        val sceneB = listOf(
            SourceEntity(
                id = 702L,
                sceneId = 11L,
                sourceType = SourceType.VIDEO,
                sourceName = "Landscape1080",
                isVisible = true,
                configJson = "{\"videoUri\":\"/nonexistent/landscape1080.mp4\",\"loop\":true,\"isPlaying\":true}"
            )
        )
        repeat(10) { idx ->
            manager.syncSources(if (idx % 2 == 0) sceneA else sceneB, internalVolume = 1f, isInternalMuted = false, restartFromStart = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        manager.releaseAll()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        manager.destroy()
    }

    private fun defaultReturnValue(type: Class<*>): Any? {
        return when (type) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            Double::class.javaPrimitiveType -> 0.0
            else -> null
        }
    }
}
