package com.zerolag.livestudio.util

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.ui.theme.KuLiveTheme
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.ui.components.SupportReportCard
import com.zerolag.livestudio.ui.screens.GeneralSettingsScreen
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SessionReportGeneratorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Application

    private fun clearRobolectricFileProviderCache() {
        runCatching {
            val field = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val cache = field.get(null) as? MutableMap<*, *>
            cache?.let { synchronized(it) { it.clear() } }
        }
    }

    @Before
    fun setUp() {
        clearRobolectricFileProviderCache()
        context = ApplicationProvider.getApplicationContext()
        StreamDiagnosticLogger.wallTimeProvider = { System.currentTimeMillis() }
        StreamDiagnosticLogger.clearSessionSecrets()
        SessionReportGenerator.clearAllReports(context)
    }

    @After
    fun tearDown() {
        StreamDiagnosticLogger.wallTimeProvider = { System.currentTimeMillis() }
        StreamDiagnosticLogger.clearSessionSecrets()
        SessionReportGenerator.clearAllReports(context)
        clearRobolectricFileProviderCache()
    }

    @Test
    fun reportContainsAllFourSections_redactsSecretsToHostOnly_andWritesExpectedFileName() {
        val t0 = 1_732_800_000_000L // fixed epoch ms
        StreamDiagnosticLogger.wallTimeProvider = { t0 }
        StreamDiagnosticLogger.setSessionSecrets(
            rtmpUrl = "rtmp://user:myPass99@a.rtmp.youtube.com/live2",
            streamKey = "abcd-1234-secret-key"
        )

        StreamDiagnosticLogger.logEvent(
            "STREAM_START",
            "profile=1080p host=a.rtmp.youtube.com rtmp_url=rtmp://user:myPass99@a.rtmp.youtube.com/live2/abcd-1234-secret-key",
            nowMs = t0
        )
        StreamDiagnosticLogger.logSample(
            state = StreamState.LIVE,
            bytesSent = 100_000L,
            bitrateKbps = 4500,
            queueSize = 3,
            queueSpanMs = 80L,
            encodedFps = 60,
            droppedFrames = 2,
            waitingForNextKeyframe = false,
            reconnectAttempt = 0,
            networkType = "WiFi",
            thermalStatus = "NONE",
            batteryTempC = 36.4,
            freeMemMb = 920L,
            nowMs = t0 + 5_000L
        )
        StreamDiagnosticLogger.logEvent(
            "CONNECTION_LOST",
            "reason=Socket write error token=tok_secret_999 password=pass_xyz url=https://overlay.example.com/widget?token=secret123",
            nowMs = t0 + 10_000L
        )
        StreamDiagnosticLogger.logEvent("RECONNECT_START", "attempt=1 reason=Socket write error", nowMs = t0 + 11_000L)
        StreamDiagnosticLogger.logEvent("CONNECTED", "attempt=1 downtimeMs=41000 bytes=105000", nowMs = t0 + 51_000L)
        StreamDiagnosticLogger.logEvent("PAUSE", "state=PAUSED", nowMs = t0 + 60_000L)
        StreamDiagnosticLogger.logEvent("RESUME", "state=LIVE", nowMs = t0 + 70_000L)
        StreamDiagnosticLogger.logEvent("SCENE_CHANGE", "sceneId=2", nowMs = t0 + 80_000L)
        StreamDiagnosticLogger.logEvent("MIC_SILENCED", "otherAppMic=VOICE_COMMUNICATION", nowMs = t0 + 90_000L)
        StreamDiagnosticLogger.logEvent("ENCODER_RESTART", "reason=manual", nowMs = t0 + 100_000L)
        StreamDiagnosticLogger.logEvent("THERMAL_CHANGE", "status=LIGHT", nowMs = t0 + 110_000L)
        StreamDiagnosticLogger.logEvent("NETWORK_CHANGE", "status=available net=Mobile", nowMs = t0 + 120_000L)
        StreamDiagnosticLogger.logEvent("APP_BACKGROUND", "", nowMs = t0 + 130_000L)
        StreamDiagnosticLogger.logEvent("APP_FOREGROUND", "", nowMs = t0 + 140_000L)
        StreamDiagnosticLogger.logEvent("STREAM_STOP", "durationSec=150 reconnects=1 downtimeMs=41000 drops=2", nowMs = t0 + 150_000L)

        CrashReportManager.recordBreadcrumb("BrowserLayerManager", "Loaded https://overlay.example.com/hud?jwt=secret_jwt")
        CrashReportManager.appendToCrashLog(context, "Previous crash note on https://api.example.com/v1?token=abc123\n")

        val reportTime = t0 + 155_000L
        val generated = SessionReportGenerator.buildReport(context, nowMs = reportTime)
        val expectedStamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date(reportTime))
        assertEquals("KU_LIVE_Report_${expectedStamp}.txt", generated.fileName)

        val text = generated.fullText
        // Section headers present in order
        val idxA = text.indexOf("A) SUMMARY")
        val idxB = text.indexOf("B) PROBABLE CAUSE")
        val idxC = text.indexOf("C) TIMELINE")
        val idxD = text.indexOf("D) HEALTH SAMPLES")
        val idxE = text.indexOf("E) LAST CRASH REPORT")
        val idxF = text.indexOf("F) RECENT BREADCRUMBS")
        assertTrue(idxA in 0 until idxB)
        assertTrue(idxB < idxC)
        assertTrue(idxC < idxD)
        assertTrue(idxD < idxE)
        assertTrue(idxE < idxF)

        // Summary metrics & verdict
        assertTrue(text.contains("Stream duration: 2m 30s"))
        assertTrue(text.contains("Reconnects: 1 | Total downtime: 41s"))
        assertTrue(text.contains("Dropped frames: 2"))
        assertTrue(text.contains("41s"))
        assertTrue(text.contains("Unstable stream: 1 reconnects, 41s downtime"))

        // Probable cause matched Network drop with evidence
        assertTrue(text.contains("Network drop"))
        assertTrue(text.contains("Evidence ->"))

        // Timeline chronological (oldest first, newest at bottom)
        val timelineSlice = text.substring(idxC, idxD)
        val posStart = timelineSlice.indexOf("Stream started")
        val posLost = timelineSlice.indexOf("Connection lost")
        val posRec1 = timelineSlice.indexOf("Reconnect attempt 1")
        val posConn = timelineSlice.indexOf("Connected")
        val posPause = timelineSlice.indexOf("Stream paused")
        val posResume = timelineSlice.indexOf("Stream resumed")
        val posScene = timelineSlice.indexOf("Scene changed")
        val posMic = timelineSlice.indexOf("Mic silenced")
        val posEnc = timelineSlice.indexOf("Encoder restarted")
        val posTherm = timelineSlice.indexOf("Thermal changed")
        val posNet = timelineSlice.indexOf("Network changed")
        val posBg = timelineSlice.indexOf("App went to background")
        val posFg = timelineSlice.indexOf("App came to foreground")
        val posStop = timelineSlice.indexOf("Stream stopped")
        assertTrue(listOf(posStart, posLost, posRec1, posConn, posPause, posResume, posScene, posMic, posEnc, posTherm, posNet, posBg, posFg, posStop).all { it >= 0 })
        assertTrue(posStart < posLost && posLost < posRec1 && posRec1 < posConn && posConn < posPause && posPause < posResume)
        assertTrue(posResume < posScene && posScene < posMic && posMic < posEnc && posEnc < posTherm && posTherm < posNet)
        assertTrue(posNet < posBg && posBg < posFg && posFg < posStop)

        // Health sample includes all 10 fields
        val sampleSlice = text.substring(idxD, idxE)
        assertTrue(sampleSlice.contains("state=LIVE"))
        assertTrue(sampleSlice.contains("bitrate=4500kbps"))
        assertTrue(sampleSlice.contains("fps=60"))
        assertTrue(sampleSlice.contains("dropped=2"))
        assertTrue(sampleSlice.contains("queue=3"))
        assertTrue(sampleSlice.contains("freeMem=920MB"))
        assertTrue(sampleSlice.contains("thermal=NONE"))
        assertTrue(sampleSlice.contains("batt=36.4C"))
        assertTrue(sampleSlice.contains("net=WiFi"))

        // Secrets & credentials completely redacted, host preserved
        assertFalse(text.contains("abcd-1234-secret-key"))
        assertFalse(text.contains("myPass99"))
        assertFalse(text.contains("tok_secret_999"))
        assertFalse(text.contains("pass_xyz"))
        assertFalse(text.contains("secret123"))
        assertFalse(text.contains("secret_jwt"))
        assertFalse(text.contains("abc123"))
        assertTrue(text.contains("a.rtmp.youtube.com"))
        assertTrue(text.contains("overlay.example.com"))

        // File written and share intent points to FileProvider text/plain URI
        val file = SessionReportGenerator.writeReportFile(context, nowMs = reportTime)
        assertEquals("KU_LIVE_Report_${expectedStamp}.txt", file.name)
        assertTrue(file.exists() && file.readText().contains("=== KU LIVE SESSION REPORT ==="))

        val shareIntent = SessionReportGenerator.buildShareReportIntent(context, nowMs = reportTime)
        val inner = shareIntent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("text/plain", inner.type)
        val uri = inner.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)!!
        assertTrue(uri.toString().contains("fileprovider"))
    }

    @Test
    fun probableCauseRules_detectAllSevenCategories_andUnknownWhenClean() {
        val base = 1_732_810_000_000L

        // Clean session -> Unknown & Stream ended normally
        StreamDiagnosticLogger.logEvent("STREAM_START", "profile=720p", nowMs = base)
        StreamDiagnosticLogger.logSample(
            state = StreamState.LIVE,
            bytesSent = 50_000L,
            bitrateKbps = 3000,
            queueSize = 0,
            queueSpanMs = 0L,
            encodedFps = 30,
            droppedFrames = 0,
            waitingForNextKeyframe = false,
            reconnectAttempt = 0,
            networkType = "WiFi",
            thermalStatus = "NONE",
            batteryTempC = 34.0,
            freeMemMb = 900L,
            nowMs = base + 5_000L
        )
        StreamDiagnosticLogger.logEvent("STREAM_STOP", "durationSec=30 reconnects=0 downtimeMs=0 drops=0", nowMs = base + 30_000L)

        val cleanReport = SessionReportGenerator.buildReport(context, nowMs = base + 35_000L)
        assertTrue(cleanReport.probableCauses.isEmpty())
        assertTrue(cleanReport.summaryVerdict.contains("Stream ended normally"))
        assertTrue(cleanReport.fullText.contains("Unknown"))

        // Trigger all 7 rules
        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logSample(
            state = StreamState.LIVE,
            bytesSent = 10_000L,
            bitrateKbps = 2500,
            queueSize = 1,
            queueSpanMs = 50L,
            encodedFps = 0, // Encoder stall
            droppedFrames = 5,
            waitingForNextKeyframe = false,
            reconnectAttempt = 0,
            networkType = "WiFi",
            thermalStatus = "MODERATE", // Phone hot
            batteryTempC = 43.2, // Phone hot > 42C
            freeMemMb = 90L, // Low memory
            nowMs = base + 5_000L,
            lowMemory = true
        )
        StreamDiagnosticLogger.logSample(
            state = StreamState.RECONNECTING,
            bytesSent = 10_000L,
            bitrateKbps = 0,
            queueSize = 5,
            queueSpanMs = 500L,
            encodedFps = 30,
            droppedFrames = 5,
            waitingForNextKeyframe = true,
            reconnectAttempt = 1,
            networkType = "Mobile", // Network changed around loss
            thermalStatus = "NONE",
            batteryTempC = 38.0,
            freeMemMb = 500L,
            nowMs = base + 10_000L
        )
        StreamDiagnosticLogger.logEvent("CONNECTION_LOST", "reason=Server disconnected", nowMs = base + 10_000L)
        StreamDiagnosticLogger.logEvent("SCREEN_CAPTURE_STOPPED", "MediaProjection stopped by system", nowMs = base + 15_000L)
        StreamDiagnosticLogger.logEvent("SERVICE_RESTART", "LiveStreamService restarted with null intent after process kill", nowMs = base + 20_000L)

        val allReport = SessionReportGenerator.buildReport(context, nowMs = base + 25_000L)
        val titles = allReport.probableCauses.map { it.title }
        assertTrue("Expected Network drop, got $titles", titles.contains("Network drop"))
        assertTrue("Expected Phone hot, got $titles", titles.contains("Phone hot"))
        assertTrue("Expected Low memory, got $titles", titles.contains("Low memory"))
        assertTrue("Expected Encoder stall, got $titles", titles.contains("Encoder stall"))
        assertTrue("Expected Screen capture stopped, got $titles", titles.contains("Screen capture stopped"))
        assertTrue("Expected Server side, got $titles", titles.contains("Server side"))
        assertTrue("Expected Battery saver or background kill, got $titles", titles.contains("Battery saver or background kill"))
    }

    @Test
    fun nativeCrashWithVideoLayerActive_populatesVerdictAndUnifiedReport() {
        CrashReportManager.recordBreadcrumb("VideoPlayerManager", "source=12 player created")
        CrashReportManager.appendToCrashLog(
            context,
            "SYSTEM PROCESS EXIT (REASON_CRASH_NATIVE)\nTimestamp: 1732800000000 (2024-11-28 18:22:00.000)\n"
        )
        val report = SessionReportGenerator.buildReport(context)
        assertTrue(report.summaryVerdict.contains("App crashed (native)"))
        assertTrue(report.summaryVerdict.contains("while video layer was active"))
        assertTrue(report.fullText.contains("REASON_CRASH_NATIVE"))
        assertTrue(report.fullText.contains("source=12 player created"))
    }

    @Test
    fun generalSettingsShowsSupportReportSection_withoutOldCrashAndStreamLogCards_andButtonsWork() {
        CrashReportManager.appendToCrashLog(context, "SYSTEM PROCESS EXIT (REASON_CRASH_NATIVE)\n")
        StreamDiagnosticLogger.logEvent("STREAM_START", "profile=720p")

        composeRule.setContent {
            KuLiveTheme {
                GeneralSettingsScreen(isLoading = false, onNavigate = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("developer_settings_card"))
        composeRule.onNodeWithText("Developer Settings").assertIsDisplayed()
        composeRule.onAllNodesWithTag("support_report_card").assertCountEquals(0)
        composeRule.onNodeWithTag("developer_settings_card").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("support_report_card"))
        composeRule.onNodeWithTag("support_report_card").assertIsDisplayed()
        composeRule.onNodeWithTag("share_report_button").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("copy_report_button").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("clear_old_reports_button").assertIsDisplayed().assertIsEnabled()

        // Old separate cards must not exist in GeneralSettingsScreen
        composeRule.onAllNodesWithTag("last_crash_report_card").assertCountEquals(0)
        composeRule.onAllNodesWithTag("copy_stream_log_button").assertCountEquals(0)
    }

    @Test
    fun supportReportCard_copyShareAndClearButtons_workEndToEnd() {
        StreamDiagnosticLogger.logEvent("STREAM_START", "profile=1080p")
        CrashReportManager.recordBreadcrumb("Test", "Breadcrumb sample")
        val reportsDir = CrashReportManager.getCrashReportsDir(context)
        File(reportsDir, "crash_12345.txt").writeText("Crash entry")

        composeRule.setContent {
            KuLiveTheme {
                SupportReportCard()
            }
        }
        composeRule.waitForIdle()

        // Copy report writes full Session Report to clipboard
        composeRule.onNodeWithTag("copy_report_button").performClick()
        composeRule.waitForIdle()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.contains("=== KU LIVE SESSION REPORT ===") == true
        }
        val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue(clipText.contains("A) SUMMARY"))
        assertTrue(clipText.contains("Breadcrumb sample"))

        // Share report triggers Android chooser intent with KU_LIVE_Report_*.txt
        composeRule.onNodeWithTag("share_report_button").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Shadows.shadowOf(context).peekNextStartedActivity() != null ||
                (ShadowToast.getTextOfLatestToast()?.contains("Failed") == true)
        }
        val shareToast = ShadowToast.getTextOfLatestToast()
        assertFalse("Unexpected share error toast: $shareToast", shareToast?.contains("Failed") == true)
        val launched = Shadows.shadowOf(context).nextStartedActivity
        assertNotNull(launched)
        assertEquals(Intent.ACTION_CHOOSER, launched.action)

        // Clear old reports deletes crash files, breadcrumbs, and stream logs
        composeRule.onNodeWithTag("clear_old_reports_button").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !SessionReportGenerator.hasAnyReportData(context)
        }
        assertTrue(CrashReportManager.getCrashReportFiles(context).isEmpty())
        assertEquals("", CrashReportManager.readCrashLog(context))
        assertTrue(CrashReportManager.getBreadcrumbsSnapshot().isEmpty())
        assertTrue(StreamDiagnosticLogger.getEntriesSnapshot().isEmpty())
    }

    @Test
    fun verdictUsesUnstableStreamFor3PlusReconnectsOrOver20sDowntime_andReconnectSucceededForShortOutage() {
        val base = 1_732_820_000_000L

        // Short 12s single outage -> keeps "reconnect succeeded" verdict
        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logEvent("STREAM_START", "profile=1080p", nowMs = base)
        StreamDiagnosticLogger.logEvent("CONNECTION_LOST", "reason=No send progress", nowMs = base + 10_000L)
        StreamDiagnosticLogger.logEvent("CONNECTED", "attempt=1 downtimeMs=12000 bytes=50000", nowMs = base + 22_000L)
        StreamDiagnosticLogger.logEvent("STREAM_STOP", "durationSec=60 reconnects=1 downtimeMs=12000 drops=0", nowMs = base + 60_000L)
        val shortReport = SessionReportGenerator.buildReport(context, nowMs = base + 65_000L)
        assertTrue(shortReport.summaryVerdict.contains("reconnect succeeded"))
        assertFalse(shortReport.summaryVerdict.contains("Unstable stream"))

        // 3 reconnects (even with <= 20s total downtime) -> "Unstable stream"
        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logEvent("STREAM_START", "profile=1080p", nowMs = base)
        StreamDiagnosticLogger.logEvent("STREAM_STOP", "durationSec=120 reconnects=3 downtimeMs=15000 drops=1", nowMs = base + 120_000L)
        val threeRecReport = SessionReportGenerator.buildReport(context, nowMs = base + 125_000L)
        assertEquals("Unstable stream: 3 reconnects, 15s downtime", threeRecReport.summaryVerdict)

        // > 20s downtime (with 1 reconnect) -> "Unstable stream"
        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logEvent("STREAM_START", "profile=1080p", nowMs = base)
        StreamDiagnosticLogger.logEvent("STREAM_STOP", "durationSec=120 reconnects=1 downtimeMs=25000 drops=1", nowMs = base + 120_000L)
        val highDowntimeReport = SessionReportGenerator.buildReport(context, nowMs = base + 125_000L)
        assertEquals("Unstable stream: 1 reconnects, 25s downtime", highDowntimeReport.summaryVerdict)
    }

    @Test
    fun probableCauses_distinguishSendStallFromNetworkDrop_detectWifiRssiDrop_andIgnoreDualMicUnbind() {
        val base = 1_732_830_000_000L

        // 1) "No send progress" without network drop or RSSI loss -> "Send stalled", NOT "Network drop";
        //    DUAL_MIC_SERVICE_UNBOUND -> NOT "Battery saver or background kill"
        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logEvent("CONNECTION_LOST", "reason=No send progress", nowMs = base + 5_000L)
        StreamDiagnosticLogger.logEvent("DUAL_MIC_SERVICE_UNBOUND", "Dual Mic service unbound", nowMs = base + 10_000L)
        val stallReport = SessionReportGenerator.buildReport(context, nowMs = base + 15_000L)
        val stallTitles = stallReport.probableCauses.map { it.title }
        assertTrue(stallTitles.contains("Send stalled (sender stuck or server not accepting data)"))
        assertFalse(stallTitles.contains("Network drop"))
        assertFalse(stallTitles.contains("Battery saver or background kill"))

        // 2) WiFi RSSI degradation near CONNECTION_LOST -> "Network drop"; powerSaveMode=true -> "Battery saver or background kill"
        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logSample(
            state = StreamState.LIVE,
            bytesSent = 50_000L,
            bitrateKbps = 4500,
            queueSize = 0,
            queueSpanMs = 0L,
            encodedFps = 60,
            droppedFrames = 0,
            waitingForNextKeyframe = false,
            reconnectAttempt = 0,
            networkType = "WiFi",
            thermalStatus = "NONE",
            batteryTempC = 35.0,
            freeMemMb = 800L,
            powerSaveMode = false,
            wifiRssiDbm = -58,
            nowMs = base + 5_000L
        )
        StreamDiagnosticLogger.logSample(
            state = StreamState.LIVE,
            bytesSent = 55_000L,
            bitrateKbps = 2000,
            queueSize = 4,
            queueSpanMs = 400L,
            encodedFps = 60,
            droppedFrames = 0,
            waitingForNextKeyframe = false,
            reconnectAttempt = 0,
            networkType = "WiFi",
            thermalStatus = "NONE",
            batteryTempC = 35.5,
            freeMemMb = 800L,
            powerSaveMode = true,
            wifiRssiDbm = -86,
            nowMs = base + 10_000L
        )
        StreamDiagnosticLogger.logEvent("CONNECTION_LOST", "reason=No send progress", nowMs = base + 12_000L)

        val rssiAndPowerReport = SessionReportGenerator.buildReport(context, nowMs = base + 15_000L)
        val titles = rssiAndPowerReport.probableCauses.map { it.title }
        assertTrue("Expected Network drop on WiFi RSSI drop, got $titles", titles.contains("Network drop"))
        assertTrue("Expected Battery saver or background kill on powerSave=true, got $titles", titles.contains("Battery saver or background kill"))
        assertTrue(rssiAndPowerReport.fullText.contains("powerSave=true"))
    }

    @Test
    fun summaryPipelineAndHealthSamples_includeSenderStateAbrKeyframeBytesAndStallMarker() {
        val base = 1_732_840_000_000L
        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logSample(
            state = StreamState.LIVE,
            bytesSent = 100_000L,
            bitrateKbps = 2600,
            queueSize = 10,
            queueSpanMs = 500L,
            encodedFps = 60,
            droppedFrames = 0,
            waitingForNextKeyframe = false,
            reconnectAttempt = 0,
            networkType = "WiFi",
            thermalStatus = "NONE",
            batteryTempC = 36.0,
            freeMemMb = 900L,
            senderState = "writing",
            abrBitrateKbps = 2700,
            lastKeyframeKb = 180,
            enqueuedBytes = 150_000L,
            pacerTokensKb = 64L,
            nowMs = base + 5_000L
        )
        // Second LIVE sample with identical bytesSent -> must be flagged with " <<"
        StreamDiagnosticLogger.logSample(
            state = StreamState.LIVE,
            bytesSent = 100_000L,
            bitrateKbps = 0,
            queueSize = 15,
            queueSpanMs = 1500L,
            encodedFps = 60,
            droppedFrames = 1,
            waitingForNextKeyframe = false,
            reconnectAttempt = 0,
            networkType = "WiFi",
            thermalStatus = "NONE",
            batteryTempC = 36.2,
            freeMemMb = 900L,
            senderState = "sleeping in pacer",
            abrBitrateKbps = 2700,
            lastKeyframeKb = 180,
            enqueuedBytes = 250_000L,
            pacerTokensKb = 12L,
            nowMs = base + 10_000L
        )
        // Third LIVE sample where bytes advance -> must NOT have " <<"
        StreamDiagnosticLogger.logSample(
            state = StreamState.LIVE,
            bytesSent = 180_000L,
            bitrateKbps = 2700,
            queueSize = 2,
            queueSpanMs = 60L,
            encodedFps = 60,
            droppedFrames = 1,
            waitingForNextKeyframe = false,
            reconnectAttempt = 0,
            networkType = "WiFi",
            thermalStatus = "NONE",
            batteryTempC = 36.2,
            freeMemMb = 900L,
            senderState = "writing",
            abrBitrateKbps = 2700,
            lastKeyframeKb = 180,
            enqueuedBytes = 250_000L,
            pacerTokensKb = 48L,
            nowMs = base + 15_000L
        )

        val report = SessionReportGenerator.buildReport(context, nowMs = base + 20_000L)
        val text = report.fullText
        assertTrue(text.contains("Pipeline: sender=writing | abrSetting=2700kbps | lastKeyframe=180KB | enqueued=250000B vs socket=180000B | pacerTokens=48KB"))

        val idxD = text.indexOf("D) HEALTH SAMPLES")
        val idxE = text.indexOf("E) LAST CRASH REPORT")
        val sampleLines = text.substring(idxD, idxE).lines().filter { it.contains("| state=LIVE") }
        assertEquals(3, sampleLines.size)
        assertTrue(sampleLines[0].contains("sender=writing") && sampleLines[0].contains("abr=2700kbps") && !sampleLines[0].endsWith("<<"))
        assertTrue(sampleLines[1].contains("sender=sleeping in pacer") && sampleLines[1].endsWith("<<"))
        assertFalse(sampleLines[2].endsWith("<<"))
        assertTrue(sampleLines[0].contains("vbytes/abytes=0/0"))
    }

    @Test
    fun timelineCollapsesConsecutiveEvents_capsEachTypeAt5_andEmitsStreamStoppedOnce() {
        val base = 1_732_850_000_000L
        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logEvent("STREAM_START", "profile=1080p", nowMs = base)

        // 10 consecutive PACER_WAIT_CAPPED events -> collapsed into single "x10 (... to ...)" line
        for (i in 0 until 10) {
            StreamDiagnosticLogger.logEvent(
                "PACER_WAIT_CAPPED",
                "waitedMs=400 pkt=12000",
                nowMs = base + 5_000L + (i * 1_000L)
            )
        }

        // 8 non-consecutive RECONNECT_START events interspersed with CONNECTED -> capped at 5 per type
        for (i in 0 until 8) {
            val t = base + 30_000L + (i * 10_000L)
            StreamDiagnosticLogger.logEvent("RECONNECT_START", "attempt=${i + 1} reason=Drop", nowMs = t)
            StreamDiagnosticLogger.logEvent("CONNECTED", "attempt=${i + 1} downtimeMs=1000 bytes=1024", nowMs = t + 2_000L)
        }

        // Duplicate STREAM_STOP -> emitted at most once
        StreamDiagnosticLogger.logEvent("STREAM_STOP", "durationSec=150 reconnects=8 downtimeMs=8000 drops=0", nowMs = base + 150_000L)
        StreamDiagnosticLogger.logEvent("STREAM_STOP", "durationSec=150 reconnects=8 downtimeMs=8000 drops=0", nowMs = base + 151_000L)

        val report = SessionReportGenerator.buildReport(context, nowMs = base + 155_000L)
        val idxC = report.fullText.indexOf("C) TIMELINE")
        val idxD = report.fullText.indexOf("D) HEALTH SAMPLES")
        val timelineSection = report.fullText.substring(idxC, idxD)

        assertTrue("Expected collapsed pacer x10 line:\n$timelineSection", timelineSection.contains("Pacer wait capped x10"))
        assertEquals(1, timelineSection.lines().count { it.contains("Pacer wait capped") })
        assertEquals(5, timelineSection.lines().count { it.contains("Reconnect attempt") })
        assertEquals(5, timelineSection.lines().count { it.contains("Connected (") })
        assertEquals(1, timelineSection.lines().count { it.contains("Stream stopped") })
    }

    @Test
    fun pacerWaitCappedDoesNotTriggerSendStall_whileSleepingInPacerOver6sDoes_andDualMicDisconnectedIgnored() {
        val base = 1_732_860_000_000L
        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logEvent("PACER_WAIT_CAPPED", "waitedMs=400 pkt=8000", nowMs = base + 1_000L)
        StreamDiagnosticLogger.logEvent("DUAL_MIC_SERVICE_DISCONNECTED", "Dual Mic service disconnected", nowMs = base + 2_000L)
        val noStallReport = SessionReportGenerator.buildReport(context, nowMs = base + 10_000L)
        val noStallTitles = noStallReport.probableCauses.map { it.title }
        assertFalse(noStallTitles.contains("Send stalled (sender stuck or server not accepting data)"))
        assertFalse(noStallTitles.contains("Battery saver or background kill"))

        // 3 consecutive samples sleeping in pacer spanning 10s (> 6s) -> triggers Send stalled
        StreamDiagnosticLogger.clear()
        for (i in 0..2) {
            StreamDiagnosticLogger.logSample(
                state = StreamState.LIVE,
                bytesSent = 50_000L,
                bitrateKbps = 0,
                queueSize = 5,
                queueSpanMs = 500L,
                encodedFps = 60,
                droppedFrames = 0,
                waitingForNextKeyframe = false,
                reconnectAttempt = 0,
                networkType = "WiFi",
                thermalStatus = "NONE",
                batteryTempC = 35.0,
                freeMemMb = 800L,
                senderState = "sleeping in pacer",
                nowMs = base + (i * 5_000L)
            )
        }
        val stallReport = SessionReportGenerator.buildReport(context, nowMs = base + 15_000L)
        assertTrue(stallReport.probableCauses.any { it.title == "Send stalled (sender stuck or server not accepting data)" })
    }

    @Test
    fun dropsByReason_vbytesAbytes_longestDuration_wifiToMobileVerdict_and300KbCapPreservingHealthSamples() {
        val base = 1_732_870_000_000L
        StreamDiagnosticLogger.clear()
        StreamDiagnosticLogger.logEvent("STREAM_START", "profile=1080p", nowMs = base)
        StreamDiagnosticLogger.logSample(
            state = StreamState.LIVE,
            bytesSent = 100_000L,
            bitrateKbps = 4500,
            queueSize = 1,
            queueSpanMs = 50L,
            encodedFps = 60,
            droppedFrames = 7,
            waitingForNextKeyframe = false,
            reconnectAttempt = 0,
            networkType = "WiFi",
            thermalStatus = "NONE",
            batteryTempC = 36.0,
            freeMemMb = 750L,
            socketVideoBytes = 85_000L,
            socketAudioBytes = 15_000L,
            dropsQueueSpan = 2,
            dropsQueueCapacity = 3,
            dropsWaitingKeyframe = 2,
            nowMs = base + 10_000L
        )
        StreamDiagnosticLogger.logEvent("CONNECTION_LOST", "reason=Connection timed out", nowMs = base + 20_000L)
        StreamDiagnosticLogger.logEvent("NETWORK_BITRATE_POLICY", "WiFi->Mobile bitrate<=4000kbps fps<=30", nowMs = base + 35_000L)
        StreamDiagnosticLogger.logEvent("CONNECTED", "attempt=1 downtimeMs=18000 bytes=200000", nowMs = base + 38_000L)
        // Deliberately pass shorter durationSec=30 vs real span 180s -> longest duration (3m 0s) must win
        StreamDiagnosticLogger.logEvent(
            "STREAM_STOP",
            "durationSec=30 reconnects=1 downtimeMs=18000 drops=7 dropsSpan=2 dropsCap=3 dropsWaitKf=2",
            nowMs = base + 180_000L
        )

        // Add huge >350 KB crash log and breadcrumbs to test 300 KB cap while keeping ALL D) HEALTH SAMPLES
        CrashReportManager.getCrashLogFile(context).writeText("UNCAUGHT EXCEPTION test\n" + "X".repeat(340 * 1024))
        for (i in 0 until 20) {
            CrashReportManager.recordBreadcrumb("Tag", "Breadcrumb #$i " + "Y".repeat(500))
        }

        val report = SessionReportGenerator.buildReport(context, nowMs = base + 185_000L)
        val text = report.fullText

        assertEquals("Network lost for 18s (WiFi no internet), switched to Mobile", report.summaryVerdict)
        assertTrue(text.contains("Stream duration: 3m 0s"))
        assertTrue(text.contains("Drops by reason: queue span=2, queue capacity=3, waiting-for-keyframe=2"))
        assertTrue(text.contains("vbytes/abytes=85000/15000"))

        val bytes = text.toByteArray(Charsets.UTF_8).size
        assertTrue("Report bytes ($bytes) must be <= 300KB", bytes <= 300 * 1024)
        // Health sample must NOT be truncated
        assertTrue(text.contains("vbytes/abytes=85000/15000"))
    }

    @Test
    fun persistedReconnectFailureSnapshot_appearsInSectionH_andClearsCorrectly() {
        StreamDiagnosticLogger.clearReconnectFailureSnapshot(context)

        // Before persistence, report Section H should show (none)
        val report1 = SessionReportGenerator.buildReport(context)
        assertTrue(report1.fullText.contains("H) LAST DISCONNECT / RECONNECT FAILURE SNAPSHOT"))
        assertTrue(report1.fullText.contains("(none)"))

        // Persist a failure snapshot
        StreamDiagnosticLogger.persistReconnectFailureSnapshot(
            context = context,
            reason = "No keyframe or socket send progress within 8s",
            attempt = 2,
            queueSize = 44,
            abrSetting = 2500,
            lastKeyframeSize = 512_000L,
            pacerWaitCount = 5
        )

        val report2 = SessionReportGenerator.buildReport(context)
        assertTrue(report2.fullText.contains("H) LAST DISCONNECT / RECONNECT FAILURE SNAPSHOT"))
        assertTrue(report2.fullText.contains("No keyframe or socket send progress within 8s"))
        assertTrue(report2.fullText.contains("Attempt: 2"))
        assertTrue(report2.fullText.contains("Queue Size: 44"))

        // Clear snapshot
        StreamDiagnosticLogger.clearReconnectFailureSnapshot(context)
        val report3 = SessionReportGenerator.buildReport(context)
        assertTrue(report3.fullText.contains("(none)"))
    }
}
