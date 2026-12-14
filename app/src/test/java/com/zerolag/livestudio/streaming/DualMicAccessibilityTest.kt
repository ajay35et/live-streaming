package com.zerolag.livestudio.streaming

import android.app.Activity
import android.app.Application
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaRecorder
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.DualMicAccessibilityService
import com.example.R
import com.example.ui.theme.KuLiveTheme
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.encoder.AudioEncoder
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.streaming.service.LiveStreamService
import com.zerolag.livestudio.ui.components.DUAL_MIC_BACKGROUND_HINT_MESSAGE
import com.zerolag.livestudio.ui.components.DUAL_MIC_LIVE_DISCONNECT_HINT_MESSAGE
import com.zerolag.livestudio.ui.components.DualMicCard
import com.zerolag.livestudio.ui.screens.GeneralSettingsScreen
import com.zerolag.livestudio.ui.screens.LivePreviewScreen
import com.zerolag.livestudio.util.CrashReportManager
import com.zerolag.livestudio.util.OemBackgroundSettings
import com.zerolag.livestudio.util.SessionReportGenerator
import com.zerolag.livestudio.util.StreamDiagnosticLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DualMicAccessibilityTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        DualMicAccessibilityService.setServiceConnectedForTest(false)
        LiveStreamService.clearForegroundReadyState()
        Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
        runBlocking { StudioPreferences(context).setDualMicEnabled(false) }
    }

    @After
    fun tearDown() {
        DualMicAccessibilityService.setServiceConnectedForTest(false)
        LiveStreamService.clearForegroundReadyState()
        runBlocking { StudioPreferences(context).setDualMicEnabled(false) }
        val instanceField = RtmpStreamEngine::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
        instanceField.set(null, null)
    }

    @Test
    fun accessibilityServiceLifecycle_tracksConnectionAndIsPrivacySafeNoOp() {
        val controller = Robolectric.buildService(DualMicAccessibilityService::class.java).create()
        val service = controller.get()

        assertFalse(DualMicAccessibilityService.isServiceConnected.value)

        // Trigger protected onServiceConnected()
        val method = DualMicAccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
        method.isAccessible = true
        method.invoke(service)
        assertTrue(DualMicAccessibilityService.isServiceConnected.value)

        // Empty handlers must safely do nothing
        service.onAccessibilityEvent(null)
        service.onInterrupt()
        assertTrue(DualMicAccessibilityService.isServiceConnected.value)

        service.onUnbind(null)
        assertFalse(DualMicAccessibilityService.isServiceConnected.value)

        method.invoke(service)
        assertTrue(DualMicAccessibilityService.isServiceConnected.value)

        controller.destroy()
        assertFalse(DualMicAccessibilityService.isServiceConnected.value)
    }

    @Test
    fun isAccessibilityEnabledInSystem_parsesFullAndShortComponentNames() {
        assertFalse(DualMicAccessibilityService.isAccessibilityEnabledInSystem(context))

        val component = DualMicAccessibilityService.getServiceComponentName(context)
        Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "com.other/com.other.Service:${component.flattenToString()}"
        )
        assertTrue(DualMicAccessibilityService.isAccessibilityEnabledInSystem(context))

        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            component.flattenToShortString()
        )
        assertTrue(DualMicAccessibilityService.isAccessibilityEnabledInSystem(context))

        Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        assertFalse(DualMicAccessibilityService.isAccessibilityEnabledInSystem(context))
    }

    @Test
    fun manifestAndXmlConfig_haveZeroContentRetrievalAndRequiredAttributes() {
        val serviceComponent = ComponentName(context, DualMicAccessibilityService::class.java)
        @Suppress("DEPRECATION")
        val serviceInfo = context.packageManager.getServiceInfo(serviceComponent, PackageManager.GET_META_DATA)
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", serviceInfo.permission)
        assertTrue(serviceInfo.exported)
        assertEquals(R.xml.dual_mic_accessibility_config, serviceInfo.metaData.getInt("android.accessibilityservice"))

        val expectedDesc = "Allows KU LIVE and games to share microphone access without reading screen content."
        assertEquals(expectedDesc, context.getString(R.string.dual_mic_service_description))

        val parser = context.resources.getXml(R.xml.dual_mic_accessibility_config)
        val attrs = mutableMapOf<String, String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "accessibility-service") {
                for (i in 0 until parser.attributeCount) {
                    attrs[parser.getAttributeName(i)] = parser.getAttributeValue(i)
                }
            }
            event = parser.next()
        }
        assertEquals("false", attrs["canRetrieveWindowContent"])
        assertEquals("true", attrs["isAccessibilityTool"])
        assertEquals("100", attrs["notificationTimeout"])

        val eventTypes = attrs["accessibilityEventTypes"]
        assertNotNull("accessibilityEventTypes must be set", eventTypes)
        val eventParsed = eventTypes!!.removePrefix("0x").toIntOrNull(16) ?: eventTypes.toIntOrNull()
        assertTrue(
            "accessibilityEventTypes must be typeWindowStateChanged (0x20), got=$eventTypes",
            eventTypes == "typeWindowStateChanged" || eventParsed == 0x20
        )

        val flags = attrs["accessibilityFlags"]
        assertNotNull("accessibilityFlags must be set", flags)
        val flagsParsed = flags!!.removePrefix("0x").toIntOrNull(16) ?: flags.toIntOrNull()
        assertTrue(
            "accessibilityFlags must be flagDefault (0x1), got=$flags",
            flags == "flagDefault" || flagsParsed == 0x1
        )
    }

    @Test
    fun studioPreferences_persistsDualMicEnabled() {
        runBlocking {
            val prefs = StudioPreferences(context)
            assertFalse(prefs.isDualMicEnabledSync())
            assertFalse(prefs.dualMicEnabled.first())

            prefs.setDualMicEnabled(true)
            assertTrue(prefs.isDualMicEnabledSync())
            assertTrue(prefs.dualMicEnabled.first())

            prefs.setDualMicEnabled(false)
            assertFalse(prefs.isDualMicEnabledSync())
            assertFalse(prefs.dualMicEnabled.first())
        }
    }

    @Test
    fun liveStreamService_showsOneTimeDisconnectNoticeWithoutSpamming() {
        val service = Robolectric.buildService(LiveStreamService::class.java).create().get()

        // Not live -> no notice
        assertNull(service.handleDualMicConnectionChangedDuringLive(isConnected = false, isSessionLive = false, isDualMicPrefEnabled = true))

        // Live & connected -> records connected state
        assertNull(service.handleDualMicConnectionChangedDuringLive(isConnected = true, isSessionLive = true, isDualMicPrefEnabled = true))

        // Disconnects while live -> one-time notice
        val notice = service.handleDualMicConnectionChangedDuringLive(isConnected = false, isSessionLive = true, isDualMicPrefEnabled = true)
        assertEquals("Dual Mic disconnected — stream continues", notice)

        // Subsequent false emissions -> no repeat spam
        assertNull(service.handleDualMicConnectionChangedDuringLive(isConnected = false, isSessionLive = true, isDualMicPrefEnabled = true))

        // Reconnects then disconnects again -> triggers once again
        assertNull(service.handleDualMicConnectionChangedDuringLive(isConnected = true, isSessionLive = true, isDualMicPrefEnabled = true))
        val noticeAgain = service.handleDualMicConnectionChangedDuringLive(isConnected = false, isSessionLive = true, isDualMicPrefEnabled = true)
        assertEquals("Dual Mic disconnected — stream continues", noticeAgain)
    }

    @Test
    fun dualMicCard_showsGuideDialogWhenDisabledAndTestMicBar() {
        composeRule.setContent {
            KuLiveTheme {
                Box(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    DualMicCard()
                }
            }
        }

        composeRule.onNodeWithTag("dual_mic_card").assertIsDisplayed()
        composeRule.onNodeWithText("OFF").assertIsDisplayed()
        composeRule.onNodeWithTag("dual_mic_open_accessibility_off_button").assertIsDisplayed()

        // Toggle switch ON while accessibility service is disabled -> opens setup guide dialog
        composeRule.onNodeWithTag("dual_mic_switch").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("dual_mic_guide_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("dual_mic_open_settings_button").assertIsDisplayed()
        composeRule.onNodeWithTag("dual_mic_cancel_dialog_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("dual_mic_guide_dialog").assertDoesNotExist()
        composeRule.onNodeWithText("OFF").assertIsDisplayed()

        // Toggle Test panel
        composeRule.onNodeWithTag("dual_mic_test_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dual_mic_test_panel").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Open game voice chat and speak to test.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun dualMicCard_statusChipReflectsActiveAndServiceOffStates() {
        runBlocking {
            val prefs = StudioPreferences(context)
            prefs.setDualMicEnabled(true)
        }
        DualMicAccessibilityService.setServiceConnectedForTest(true)

        composeRule.setContent {
            KuLiveTheme {
                DualMicCard()
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Active").assertIsDisplayed()

        DualMicAccessibilityService.setServiceConnectedForTest(false)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Service OFF").assertIsDisplayed()
        composeRule.onNodeWithTag("dual_mic_service_off_warning").assertIsDisplayed()
    }

    @Test
    fun livePreviewScreen_showsDualMicOffBannerAndMicBarWithoutStoppingStream() {
        runBlocking {
            StudioPreferences(context).setDualMicEnabled(true)
        }
        DualMicAccessibilityService.setServiceConnectedForTest(false)

        composeRule.setContent {
            KuLiveTheme {
                LivePreviewScreen(
                    streamState = StreamState.LIVE,
                    bitrateKbps = 4500,
                    fps = 60,
                    durationSeconds = 12L,
                    droppedFrames = 0,
                    errorMessage = null,
                    onStopLiveClick = {},
                    onNavigate = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dual_mic_off_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Dual Mic OFF: service disabled (Open Settings)").assertIsDisplayed()
        composeRule.onNodeWithTag("live_preview_mic_level").assertExists()
    }

    @Test
    fun dualMicRecordingConflict_respectsLiveStateAccessibilityStatusOwnSessionsAnd60sCooldown() {
        val service = Robolectric.buildService(LiveStreamService::class.java).create().get()
        service.resetDualMicWarningCooldownForTest()

        val otherAppMic = listOf(
            LiveStreamService.Companion.RecordingConfigSnapshot(
                clientAudioSessionId = 999,
                clientAudioSource = android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                isClientSilenced = false
            )
        )
        val ownMicUnsilenced = listOf(
            LiveStreamService.Companion.RecordingConfigSnapshot(
                clientAudioSessionId = 101,
                clientAudioSource = android.media.MediaRecorder.AudioSource.MIC,
                isClientSilenced = false
            )
        )
        val ownMicSilenced = listOf(
            LiveStreamService.Companion.RecordingConfigSnapshot(
                clientAudioSessionId = 101,
                clientAudioSource = android.media.MediaRecorder.AudioSource.MIC,
                isClientSilenced = true
            )
        )

        // Not live -> never triggers
        assertFalse(
            service.evaluateDualMicConflictAndNotify(
                configs = otherAppMic,
                isStreamLive = false,
                isDualMicActive = false,
                ownSessionIds = setOf(101),
                internalSessionId = -1,
                nowElapsedMs = 1_000L
            )
        )

        // Dual Mic accessibility enabled -> never triggers
        assertFalse(
            service.evaluateDualMicConflictAndNotify(
                configs = otherAppMic,
                isStreamLive = true,
                isDualMicActive = true,
                ownSessionIds = setOf(101),
                internalSessionId = -1,
                nowElapsedMs = 1_000L
            )
        )

        // Own unsilenced session only -> never triggers
        assertFalse(
            service.evaluateDualMicConflictAndNotify(
                configs = ownMicUnsilenced,
                isStreamLive = true,
                isDualMicActive = false,
                ownSessionIds = setOf(101),
                internalSessionId = -1,
                nowElapsedMs = 1_000L
            )
        )

        // Other app recording while live & Dual Mic off -> triggers once
        assertTrue(
            service.evaluateDualMicConflictAndNotify(
                configs = otherAppMic,
                isStreamLive = true,
                isDualMicActive = false,
                ownSessionIds = setOf(101),
                internalSessionId = -1,
                nowElapsedMs = 10_000L
            )
        )

        // Within 60s cooldown -> suppressed even if silenced
        assertFalse(
            service.evaluateDualMicConflictAndNotify(
                configs = ownMicSilenced,
                isStreamLive = true,
                isDualMicActive = false,
                ownSessionIds = setOf(101),
                internalSessionId = -1,
                nowElapsedMs = 69_999L
            )
        )

        // At/after 60s cooldown -> triggers when own mic is silenced
        assertTrue(
            service.evaluateDualMicConflictAndNotify(
                configs = ownMicSilenced,
                isStreamLive = true,
                isDualMicActive = false,
                ownSessionIds = setOf(101),
                internalSessionId = -1,
                nowElapsedMs = 70_000L
            )
        )
    }

    @Test
    fun dualMicWarningOverlayPill_usesNonBlockingParamsUpdatesStreamMaskAndSkipsWithoutPermission() {
        val fcm = com.zerolag.livestudio.streaming.service.FloatingControlManager.getInstance(context)
        val engine = com.zerolag.livestudio.streaming.engine.RtmpStreamEngine.getInstance(context)
        fcm.dismiss()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        // Layout params must be non-touchable, non-focusable, TYPE_APPLICATION_OVERLAY, without FLAG_SECURE
        val params = fcm.createDualMicWarningLayoutParams()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            assertEquals(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, params.type)
        }
        assertTrue((params.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertTrue((params.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertEquals(0, params.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE)

        // Without overlay permission -> skips silently without crashing
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false)
        fcm.showDualMicWarningPill()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(fcm.isDualMicWarningShowing())

        // With overlay permission -> attaches pill with exact English message, updates stream overlay mask, and auto-dismisses
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        fcm.showDualMicWarningPill()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(fcm.isDualMicWarningShowing())
        val pill = fcm.getWarningPillViewForTest() as? android.view.ViewGroup
        assertNotNull(pill)
        val texts = (0 until pill!!.childCount)
            .mapNotNull { (pill.getChildAt(it) as? android.widget.TextView)?.text?.toString() }
        assertTrue(
            texts.contains("Dual Mic is off. Enable it in Settings to use mic in two apps.")
        )
        assertTrue(engine.overlayDiagnostics.isOverlayActive)
        assertNotNull(engine.overlayDiagnostics.overlayScreenRect)

        // Advancing past 4s + fade duration removes pill and clears overlay masking
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(4600))
        assertFalse(fcm.isDualMicWarningShowing())
        assertFalse(engine.overlayDiagnostics.isOverlayActive)
    }

    @Test
    fun liveStreamService_registersAndUnregistersAudioRecordingMonitorWithStreamLifecycle() {
        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()

        assertFalse(service.isAudioRecordingMonitorRegisteredForTest())
        service.registerAudioRecordingMonitor()
        assertTrue(service.isAudioRecordingMonitorRegisteredForTest())

        service.unregisterAudioRecordingMonitor()
        assertFalse(service.isAudioRecordingMonitorRegisteredForTest())

        // Re-register and ensure onDestroy cleans up cleanly
        service.registerAudioRecordingMonitor()
        assertTrue(service.isAudioRecordingMonitorRegisteredForTest())
        controller.destroy()
        assertFalse(service.isAudioRecordingMonitorRegisteredForTest())
    }

    @Test
    fun micSilenceRecovery_retriesCurrentSourceThenFallsBackToMicOncePerSession(): Unit = runBlocking {
        CrashReportManager.clearBreadcrumbs()
        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()
        service.micRecoveryGapMsForTest = 15L

        val attemptedSources = mutableListOf<Int>()
        val silencedConfigs = listOf(
            LiveStreamService.Companion.RecordingConfigSnapshot(
                clientAudioSessionId = 101,
                clientAudioSource = MediaRecorder.AudioSource.VOICE_RECOGNITION,
                isClientSilenced = true
            ),
            LiveStreamService.Companion.RecordingConfigSnapshot(
                clientAudioSessionId = 999,
                clientAudioSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                isClientSilenced = true
            )
        )

        var lastOtherSource: String? = null
        var lastOtherSilenced = false
        var lastSilencedFlag = false
        var lastAttemptCount = 0
        var lastUsedVoiceRec = false

        val job = service.processRecordingSnapshots(
            snapshots = silencedConfigs,
            isStreamLive = true,
            isDualMicPrefEnabled = true,
            isDualMicAccessibilityOn = true,
            ownSessionIds = setOf(101),
            ownMicSessionId = 101,
            internalSessionId = -1,
            recreateMicAction = { source ->
                attemptedSources.add(source)
                true
            },
            onDiagnosticsUpdated = { silenced, other ->
                lastSilencedFlag = silenced
                lastOtherSource = other
            },
            onRecoveryAttemptUpdated = { attempt, usedVoiceRec ->
                lastAttemptCount = attempt
                lastUsedVoiceRec = usedVoiceRec
            },
            isStillLiveProvider = { true },
            isStillSilencedProvider = { true },
            currentMicSourceProvider = { MediaRecorder.AudioSource.VOICE_RECOGNITION },
            onOtherAppSilencedUpdated = { silenced -> lastOtherSilenced = silenced }
        )

        assertNotNull(job)
        job!!.join()

        assertTrue(lastSilencedFlag)
        assertTrue(lastOtherSilenced)
        assertEquals("VOICE_COMMUNICATION", lastOtherSource)
        assertEquals(2, lastAttemptCount)
        assertTrue(lastUsedVoiceRec)
        assertEquals(
            listOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            ),
            attemptedSources
        )

        val crumbs = CrashReportManager.getBreadcrumbsSnapshot().filter { it.contains("[DualMic]") }
        assertTrue(crumbs.any { it.contains("recovery attempt 1/2") })
        assertTrue(crumbs.any { it.contains("recovery attempt 2/2") })
        assertTrue(crumbs.any { it.contains("VOICE_RECOGNITION") })
        assertTrue(crumbs.any { it.contains("otherAppSilenced=true") })

        controller.destroy()
    }

    @Test
    fun micSilenceRecovery_stopsEarlyWhenRecoveredAndSkipsWhenDualMicOff(): Unit = runBlocking {
        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()
        service.micRecoveryGapMsForTest = 15L

        val silencedConfigs = listOf(
            LiveStreamService.Companion.RecordingConfigSnapshot(
                clientAudioSessionId = 101,
                clientAudioSource = MediaRecorder.AudioSource.MIC,
                isClientSilenced = true
            )
        )

        // When Dual Mic is OFF, recovery must NOT run
        val offAttempts = mutableListOf<Int>()
        val noJob = service.processRecordingSnapshots(
            snapshots = silencedConfigs,
            isStreamLive = true,
            isDualMicPrefEnabled = false,
            isDualMicAccessibilityOn = false,
            ownSessionIds = setOf(101),
            ownMicSessionId = 101,
            internalSessionId = -1,
            recreateMicAction = { source -> offAttempts.add(source); true },
            isStillLiveProvider = { true },
            isStillSilencedProvider = { true }
        )
        assertNull(noJob)
        assertTrue(offAttempts.isEmpty())

        // When Dual Mic is ON and mic recovers after attempt 2 (MIC fallback from VOICE_RECOGNITION), stop and remember MIC
        val recoveryAttempts = mutableListOf<Int>()
        var rememberedWorkingSource: Int? = null
        var checkIndex = 0
        val earlyJob = service.processRecordingSnapshots(
            snapshots = silencedConfigs,
            isStreamLive = true,
            isDualMicPrefEnabled = true,
            isDualMicAccessibilityOn = true,
            ownSessionIds = setOf(101),
            ownMicSessionId = 101,
            internalSessionId = -1,
            recreateMicAction = { source -> recoveryAttempts.add(source); true },
            isStillLiveProvider = { true },
            isStillSilencedProvider = {
                checkIndex++
                checkIndex < 2 // Still silenced after attempt 1, recovered after attempt 2
            },
            currentMicSourceProvider = { MediaRecorder.AudioSource.VOICE_RECOGNITION },
            onWorkingMicSourceRemembered = { rememberedWorkingSource = it }
        )
        assertNotNull(earlyJob)
        earlyJob!!.join()

        assertEquals(
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC),
            recoveryAttempts
        )
        assertEquals(MediaRecorder.AudioSource.MIC, rememberedWorkingSource)
        controller.destroy()
    }

    @Test
    fun audioEncoder_recreatesMicHandleAndMaintainsSilenceAndMonotonicPts() {
        var nextSessionId = 500
        val createdSources = mutableListOf<Int>()
        var fakeTimeNs = 1_000_000_000L

        val rtmpClient = RtmpClient()
        val encoder = AudioEncoder(
            sampleRateHz = 48000,
            channelCount = 2,
            bitrateKbps = 128,
            rtmpClient = rtmpClient,
            elapsedRealtimeNanosProvider = { fakeTimeNs },
            nanoTimeProvider = { fakeTimeNs },
            micHandleFactory = { audioSource, _, _, _ ->
                createdSources.add(audioSource)
                val sessionId = ++nextSessionId
                object : AudioEncoder.MicCaptureHandle {
                    override val state: Int = AudioRecord.STATE_INITIALIZED
                    override val audioSessionId: Int = sessionId
                    override val audioSource: Int = audioSource
                    override fun startRecording() {}
                    override fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int = sizeInBytes
                    override fun getTimestamp(outTimestamp: AudioTimestamp, timebase: Int): Int =
                        AudioRecord.ERROR_INVALID_OPERATION
                    override fun stop() {}
                    override fun release() {}
                }
            }
        )

        val queuedPtsUs = mutableListOf<Long>()
        val mockCodec = object : AudioEncoder.AudioCodecBridge {
            private val inputBuf = java.nio.ByteBuffer.allocateDirect(8192)
            override fun dequeueInputBuffer(timeoutUs: Long): Int = 0
            override fun getInputBuffer(index: Int): java.nio.ByteBuffer = inputBuf
            override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
                queuedPtsUs.add(presentationTimeUs)
            }
            override fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int = MediaCodec.INFO_TRY_AGAIN_LATER
            override fun getOutputBuffer(index: Int): java.nio.ByteBuffer? = null
            override fun releaseOutputBuffer(index: Int, render: Boolean) {}
        }

        val isRecordingField = AudioEncoder::class.java.getDeclaredField("isRecording").apply { isAccessible = true }
        val micChannelConfigField = AudioEncoder::class.java.getDeclaredField("micChannelConfig").apply { isAccessible = true }
        val micMinBufField = AudioEncoder::class.java.getDeclaredField("micMinBufferSize").apply { isAccessible = true }
        micChannelConfigField.setInt(encoder, AudioFormat.CHANNEL_IN_MONO)
        micMinBufField.setInt(encoder, 2048)
        isRecordingField.setBoolean(encoder, true)

        assertTrue(encoder.recreateMicAudioRecord(MediaRecorder.AudioSource.MIC))
        val firstSessionId = encoder.getMicAudioSessionId()
        assertEquals(501, firstSessionId)
        assertEquals(MediaRecorder.AudioSource.MIC, encoder.getMicAudioSource())

        encoder.setStreamStartTime(fakeTimeNs)

        // 1) Normal mic frames pushed to ring -> fixed 1024-frame block processed
        encoder.pushMicFrames(ShortArray(1024) { 1200 }, 1024)
        val bytes1 = encoder.processMixBlock1024(
            codec = mockCodec,
            publish = true,
            nowElapsedNs = fakeTimeNs,
            micStreamActiveOverride = true,
            internalStreamActiveOverride = false
        )
        assertEquals(4096, bytes1)
        val pts1 = encoder.getLastAudioPtsMs()

        // 2) Underrun / silenced mic -> silence fallback still keeps continuous frames and advancing PTS
        fakeTimeNs += 21_333_333L
        val bytes2 = encoder.processMixBlock1024(
            codec = mockCodec,
            publish = true,
            nowElapsedNs = fakeTimeNs,
            micStreamActiveOverride = true,
            internalStreamActiveOverride = false
        )
        assertEquals(4096, bytes2)
        val pts2 = encoder.getLastAudioPtsMs()
        assertTrue("PTS must advance monotonically during silence fallback ($pts1 -> $pts2)", pts2 > pts1)

        // 3) Recreate with VOICE_RECOGNITION -> new session ID, source updated, monotonic PTS preserved
        assertTrue(encoder.recreateMicAudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION))
        assertEquals(502, encoder.getMicAudioSessionId())
        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, encoder.getMicAudioSource())
        fakeTimeNs += 21_333_333L
        encoder.pushMicFrames(ShortArray(1024) { 1200 }, 1024)
        val bytes3 = encoder.processMixBlock1024(
            codec = mockCodec,
            publish = true,
            nowElapsedNs = fakeTimeNs,
            micStreamActiveOverride = true,
            internalStreamActiveOverride = false
        )
        assertEquals(4096, bytes3)
        val pts3 = encoder.getLastAudioPtsMs()
        assertTrue("PTS must stay monotonic after AudioRecord recreate ($pts2 -> $pts3)", pts3 > pts2)
        assertEquals(3, queuedPtsUs.size)
        assertTrue(queuedPtsUs[0] < queuedPtsUs[1] && queuedPtsUs[1] < queuedPtsUs[2])

        assertEquals(listOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_RECOGNITION), createdSources)
        encoder.stop()
    }

    @Test
    fun dualMicCard_showsDiagnosticsCopiesToClipboardShows5sHintAndLiveRestartNotice() {
        CrashReportManager.clearBreadcrumbs()
        val engine = RtmpStreamEngine.getInstance(context)
        val component = DualMicAccessibilityService.getServiceComponentName(context)
        Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            component.flattenToString()
        )
        DualMicAccessibilityService.setServiceConnectedForTest(false)

        composeRule.setContent {
            KuLiveTheme {
                DualMicCard()
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dual_mic_diagnostics_card").assertIsDisplayed()
        composeRule.onNodeWithText("Service connected: no").assertIsDisplayed()
        composeRule.onNodeWithText("Enabled in system: yes").assertIsDisplayed()
        composeRule.onNodeWithText("Our mic silenced: no").assertIsDisplayed()
        composeRule.onNodeWithText("Other app mic: None (silenced: no)").assertIsDisplayed()
        composeRule.onNodeWithText("Mic source in use: MIC").assertIsDisplayed()
        composeRule.onNodeWithTag("dual_mic_background_hint").assertDoesNotExist()

        // After 5 seconds while enabled in system but disconnected -> show background activity hint
        composeRule.mainClock.advanceTimeBy(5_100L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dual_mic_background_hint").assertIsDisplayed()
        composeRule.onNodeWithText(DUAL_MIC_BACKGROUND_HINT_MESSAGE).assertIsDisplayed()

        // Update live recording diagnostics & connect service -> diagnostics update and 5s hint hides
        DualMicAccessibilityService.setServiceConnectedForTest(true)
        engine.updateDualMicRecordingDiagnostics(
            ourMicSilenced = true,
            otherAppMicSource = "VOICE_COMMUNICATION",
            otherAppMicSilenced = true
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Service connected: yes").assertIsDisplayed()
        composeRule.onNodeWithText("Our mic silenced: yes").assertIsDisplayed()
        composeRule.onNodeWithText("Other app mic: VOICE_COMMUNICATION (silenced: yes)").assertIsDisplayed()
        composeRule.onNodeWithText("Mic source in use: MIC").assertIsDisplayed()
        composeRule.onNodeWithTag("dual_mic_background_hint").assertDoesNotExist()

        // Copy diagnostics button writes plain-English diagnostics to clipboard
        composeRule.onNodeWithTag("dual_mic_copy_diagnostics_button").performClick()
        composeRule.waitForIdle()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
        assertTrue(copied.contains("Service connected: yes"))
        assertTrue(copied.contains("Enabled in system: yes"))
        assertTrue(copied.contains("Our mic silenced: yes"))
        assertTrue(copied.contains("Other app mic: VOICE_COMMUNICATION (silenced: yes)"))
        assertTrue(copied.contains("Mic source in use: MIC"))

        val crumbs = CrashReportManager.getBreadcrumbsSnapshot().filter { it.contains("[DualMic]") }
        assertTrue(crumbs.isNotEmpty())

        // Toggling Dual Mic while stream is live applies immediately without a restart warning
        val streamStateField = RtmpClient::class.java.getDeclaredField("_streamState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val streamStateFlow = streamStateField.get(engine.rtmpClient) as MutableStateFlow<StreamState>
        streamStateFlow.value = StreamState.LIVE
        composeRule.onNodeWithTag("dual_mic_switch").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("dual_mic_feedback_text").assertIsDisplayed()
        composeRule.onNodeWithText("Dual Mic active").assertIsDisplayed()
        assertTrue(StudioPreferences(context).isDualMicEnabledSync())

        composeRule.onNodeWithTag("dual_mic_switch").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Dual Mic OFF").assertIsDisplayed()
        assertFalse(StudioPreferences(context).isDualMicEnabledSync())

        streamStateFlow.value = StreamState.IDLE
        val instanceField = RtmpStreamEngine::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
        instanceField.set(null, null)
    }

    @Test
    fun liveStreamService_setsMicrophoneAndMediaProjectionForegroundTypes_andNotifiesOnceWhenServiceNotRunning() {
        Shadows.shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()

        runBlocking { StudioPreferences(context).setDualMicEnabled(true) }
        DualMicAccessibilityService.setServiceConnectedForTest(false)

        // Without projection consent, ACTION_START_STREAM must NOT include MEDIA_PROJECTION
        service.onStartCommand(
            Intent(context, LiveStreamService::class.java).apply {
                action = LiveStreamService.ACTION_START_STREAM
            },
            0,
            1
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val initialTypes = LiveStreamService.activeForegroundServiceTypes
        assertEquals(0, initialTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        assertTrue((initialTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0)
        assertFalse(LiveStreamService.isForegroundReadyForMicAndProjection(context))

        // One-time toast when Dual Mic is ON but accessibility service is disconnected
        val latestToast = org.robolectric.shadows.ShadowToast.getTextOfLatestToast()
        assertEquals(LiveStreamService.DUAL_MIC_SERVICE_NOT_RUNNING_MESSAGE, latestToast)
        assertNull(service.evaluateDualMicNotRunningNoticeOnStreamStart(isDualMicPrefEnabled = true, isServiceConnected = false))

        // With real projection consent via ACTION_START_SCREEN_CAPTURE, both MEDIA_PROJECTION and MICROPHONE are set
        service.onStartCommand(
            Intent(context, LiveStreamService::class.java).apply {
                action = LiveStreamService.ACTION_START_SCREEN_CAPTURE
                putExtra(LiveStreamService.EXTRA_RESULT_CODE, Activity.RESULT_OK)
                putExtra(LiveStreamService.EXTRA_RESULT_DATA, Intent())
            },
            0,
            2
        )
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(LiveStreamService.isForegroundReadyForMicAndProjection(context))
        val captureTypes = LiveStreamService.activeForegroundServiceTypes
        assertTrue((captureTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) != 0)
        assertTrue((captureTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0)

        // After resetting session notice, when connected returns null
        service.resetDualMicNoticeState()
        assertNull(service.evaluateDualMicNotRunningNoticeOnStreamStart(isDualMicPrefEnabled = true, isServiceConnected = true))

        controller.destroy()
        assertFalse(LiveStreamService.isForegroundReadyForMicAndProjection(context))
    }

    @Test
    fun liveStreamService_foregroundFallbackOrder_andStopSelfSafelyOnAndroid14Plus() {
        Shadows.shadowOf(context).grantPermissions(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.CAMERA
        )

        val proj = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        val mic = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        val cam = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA

        // Verify progressive fallback order helper
        assertEquals(
            listOf(proj or mic or cam, proj or mic, proj),
            LiveStreamService.buildForegroundTypeFallbackOrder(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                hasProjectionConsent = true,
                hasMicPerm = true,
                hasCamPerm = true
            )
        )
        assertEquals(
            listOf(mic or cam, mic),
            LiveStreamService.buildForegroundTypeFallbackOrder(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                hasProjectionConsent = false,
                hasMicPerm = true,
                hasCamPerm = true
            )
        )
        assertEquals(
            emptyList<Int>(),
            LiveStreamService.buildForegroundTypeFallbackOrder(
                sdkInt = Build.VERSION_CODES.P,
                hasProjectionConsent = true,
                hasMicPerm = true,
                hasCamPerm = true
            )
        )

        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()
        service.sdkIntOverrideForTest = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        // Case 1: full (proj|mic|cam) and proj|mic throw SecurityException -> succeeds on proj
        val attempted = mutableListOf<Int?>()
        var stopSelfCalls = 0
        service.stopSelfInvokerForTest = { stopSelfCalls++ }
        service.startForegroundInvokerForTest = { _, _, type ->
            attempted.add(type)
            if (type != proj) {
                throw SecurityException("Not allowed for type $type")
            }
        }

        val ok = service.startForegroundNotification(
            text = "Live",
            markReady = true,
            hasProjectionConsent = true
        )
        assertTrue(ok)
        assertEquals(listOf<Int?>(proj or mic or cam, proj or mic, proj), attempted)
        assertEquals(proj, LiveStreamService.activeForegroundServiceTypes)
        assertEquals(0, stopSelfCalls)

        // Case 2: All typed attempts fail on Android 14+ -> NEVER tries untyped (null), calls stopSelf() safely
        attempted.clear()
        service.startForegroundInvokerForTest = { _, _, type ->
            attempted.add(type)
            throw SecurityException("Blocked on Android 14+")
        }

        val failedOk = service.startForegroundNotification(
            text = "Live",
            markReady = true,
            hasProjectionConsent = true
        )
        assertFalse(failedOk)
        assertEquals(listOf<Int?>(proj or mic or cam, proj or mic, proj), attempted)
        assertFalse(attempted.contains(null))
        assertEquals(1, stopSelfCalls)
        assertEquals(0, LiveStreamService.activeForegroundServiceTypes)
        assertFalse(LiveStreamService.isForegroundReady.value)

        // Case 3: No projection consent and no permissions on Android 14+ -> stops safely instead of untyped crash
        Shadows.shadowOf(context).denyPermissions(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.CAMERA
        )
        attempted.clear()
        val noTypeOk = service.startForegroundNotification(
            text = "Live",
            markReady = true,
            hasProjectionConsent = false
        )
        assertFalse(noTypeOk)
        assertTrue(attempted.isEmpty())
        assertEquals(2, stopSelfCalls)

        controller.destroy()
    }

    @Test
    fun oemBackgroundSettings_returnsOrderedCandidates_skipsSecurityExceptions_andFallsBackToAppInfo() {
        val xiaomiIntents = OemBackgroundSettings.getCandidateIntents(context, "Xiaomi")
        assertEquals(
            listOf(
                "com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity",
                "com.miui.powerkeeper/com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                "com.miui.securitycenter/com.miui.powercenter.PowerSettings"
            ),
            xiaomiIntents.map { it.component?.flattenToString() }
        )

        val oppoIntents = OemBackgroundSettings.getCandidateIntents(context, "OPPO")
        assertTrue(oppoIntents.first().component?.packageName == "com.coloros.safecenter")
        val vivoIntents = OemBackgroundSettings.getCandidateIntents(context, "iQOO")
        assertTrue(vivoIntents.any { it.component?.packageName == "com.vivo.permissionmanager" })
        val samsungIntents = OemBackgroundSettings.getCandidateIntents(context, "samsung")
        assertTrue(samsungIntents.any { it.component?.packageName == "com.samsung.android.lool" })
        val huaweiIntents = OemBackgroundSettings.getCandidateIntents(context, "HUAWEI")
        assertTrue(huaweiIntents.any { it.component?.packageName == "com.huawei.systemmanager" })
        val onePlusIntents = OemBackgroundSettings.getCandidateIntents(context, "OnePlus")
        assertTrue(onePlusIntents.any { it.component?.packageName == "com.oneplus.security" })

        // Register first two Xiaomi activities in ShadowPackageManager
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val firstComp = xiaomiIntents[0].component!!
        val secondComp = xiaomiIntents[1].component!!
        shadowPm.addActivityIfNotPresent(firstComp)
        shadowPm.addActivityIfNotPresent(secondComp)
        shadowPm.addIntentFilterForActivity(
            firstComp,
            android.content.IntentFilter().apply { addCategory(Intent.CATEGORY_DEFAULT) }
        )
        shadowPm.addIntentFilterForActivity(
            secondComp,
            android.content.IntentFilter().apply { addCategory(Intent.CATEGORY_DEFAULT) }
        )

        // If first candidate throws SecurityException, helper catches and starts second candidate
        val startedComponents = mutableListOf<String>()
        val openedOem = OemBackgroundSettings.openBackgroundSettings(
            context = context,
            manufacturer = "Xiaomi",
            starter = { intent ->
                val flat = intent.component?.flattenToString() ?: intent.action.orEmpty()
                startedComponents.add(flat)
                if (intent.component == firstComp) {
                    throw SecurityException("Permission Denial: not exported")
                }
            }
        )
        assertTrue(openedOem)
        assertEquals(
            listOf(firstComp.flattenToString(), secondComp.flattenToString()),
            startedComponents
        )

        // When no OEM candidates match, falls back to ACTION_APPLICATION_DETAILS_SETTINGS
        val fallbackIntents = mutableListOf<Intent>()
        val openedFallback = OemBackgroundSettings.openBackgroundSettings(
            context = context,
            manufacturer = "Google",
            starter = { intent -> fallbackIntents.add(intent) }
        )
        assertTrue(openedFallback)
        assertEquals(1, fallbackIntents.size)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, fallbackIntents[0].action)
        assertEquals("package:${context.packageName}", fallbackIntents[0].dataString)

        // When even fallback fails, returns false cleanly without throwing
        val failedCleanly = OemBackgroundSettings.openBackgroundSettings(
            context = context,
            manufacturer = "Google",
            starter = { throw android.content.ActivityNotFoundException("None") }
        )
        assertFalse(failedCleanly)
    }

    @Test
    fun generalSettingsScreen_displaysKeepDualMicAliveRow_nextToBatteryOptimization() {
        composeRule.setContent {
            KuLiveTheme {
                GeneralSettingsScreen(
                    isLoading = false,
                    onNavigate = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("battery_optimization_card"))
        composeRule.onNodeWithTag("battery_optimization_card").assertIsDisplayed()

        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("keep_dual_mic_alive_row"))
        composeRule.onNodeWithTag("keep_dual_mic_alive_row").assertIsDisplayed()
        composeRule.onNodeWithText("Keep Dual Mic alive (autostart / background)").assertIsDisplayed()
        composeRule.onNodeWithText("Open phone autostart and background app settings").assertIsDisplayed()
    }

    @Test
    fun dualMicCard_showsLiveDisconnectHintOncePerSession_whenServiceStopsWhileLive() {
        runBlocking { StudioPreferences(context).setDualMicEnabled(true) }
        DualMicAccessibilityService.setServiceConnectedForTest(true)

        val engine = RtmpStreamEngine.getInstance(context)
        val streamStateField = RtmpClient::class.java.getDeclaredField("_streamState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val streamStateFlow = streamStateField.get(engine.rtmpClient) as MutableStateFlow<StreamState>
        streamStateFlow.value = StreamState.LIVE

        composeRule.setContent {
            KuLiveTheme {
                Box(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    DualMicCard()
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("dual_mic_live_disconnect_hint").assertDoesNotExist()

        // Accessibility service disconnects while live -> show hint once
        DualMicAccessibilityService.setServiceConnectedForTest(false)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("dual_mic_live_disconnect_hint").assertIsDisplayed()
        composeRule.onNodeWithText(DUAL_MIC_LIVE_DISCONNECT_HINT_MESSAGE).assertIsDisplayed()

        // Reconnect and disconnect again in same live session -> hint stays suppressed
        DualMicAccessibilityService.setServiceConnectedForTest(true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dual_mic_live_disconnect_hint").assertDoesNotExist()

        DualMicAccessibilityService.setServiceConnectedForTest(false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("dual_mic_live_disconnect_hint").assertDoesNotExist()

        streamStateFlow.value = StreamState.IDLE
        val instanceField = RtmpStreamEngine::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
        instanceField.set(null, null)
    }

    @Test
    fun audioEncoder_neverUsesVoiceCommunication_andPostStartWatchdogChecks10sWindow(): Unit = runBlocking {
        val createdSources = mutableListOf<Int>()
        val encoder = AudioEncoder(
            rtmpClient = RtmpClient(),
            micHandleFactory = { audioSource, _, _, _ ->
                createdSources.add(audioSource)
                object : AudioEncoder.MicCaptureHandle {
                    override val state: Int = AudioRecord.STATE_INITIALIZED
                    override val audioSessionId: Int = 701
                    override val audioSource: Int = audioSource
                    override fun startRecording() {}
                    override fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int = 0
                    override fun getTimestamp(outTimestamp: AudioTimestamp, timebase: Int): Int = AudioRecord.ERROR_INVALID_OPERATION
                    override fun stop() {}
                    override fun release() {}
                }
            }
        )
        val isRecordingField = AudioEncoder::class.java.getDeclaredField("isRecording").apply { isAccessible = true }
        val micChannelConfigField = AudioEncoder::class.java.getDeclaredField("micChannelConfig").apply { isAccessible = true }
        val micMinBufField = AudioEncoder::class.java.getDeclaredField("micMinBufferSize").apply { isAccessible = true }
        micChannelConfigField.setInt(encoder, AudioFormat.CHANNEL_IN_STEREO)
        micMinBufField.setInt(encoder, 2048)
        isRecordingField.setBoolean(encoder, true)

        assertTrue(encoder.recreateMicAudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION))
        assertEquals(MediaRecorder.AudioSource.MIC, encoder.getMicAudioSource())
        assertEquals(listOf(MediaRecorder.AudioSource.MIC), createdSources)
        encoder.stop()

        // Verify post-start 10s/2s watchdog runs 5 ticks when Dual Mic ON & connected, and recovers silenced mic
        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()
        service.micRecoveryGapMsForTest = 5L
        service.postStartWatchdogDurationMsForTest = 50L
        service.postStartWatchdogIntervalMsForTest = 10L

        var pollCount = 0
        val recoveredSources = mutableListOf<Int>()
        val watchdogJob = service.startPostStartMicSilenceWatchdog(
            isDualMicPrefEnabledProvider = { true },
            isServiceConnectedProvider = { true },
            isStillLiveProvider = { true },
            snapshotsProvider = {
                pollCount++
                listOf(
                    LiveStreamService.Companion.RecordingConfigSnapshot(
                        clientAudioSessionId = 801,
                        clientAudioSource = MediaRecorder.AudioSource.MIC,
                        isClientSilenced = pollCount == 2 // turns silenced on 2nd tick after stream start
                    )
                )
            },
            recreateMicAction = { src -> recoveredSources.add(src); true },
            ownSessionIdsProvider = { setOf(801) },
            ownMicSessionIdProvider = { 801 },
            internalSessionIdProvider = { -1 },
            currentMicSourceProvider = { MediaRecorder.AudioSource.MIC },
            watchdogDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        )
        assertNotNull(watchdogJob)
        watchdogJob!!.join()
        assertTrue("Expected 5 post-start watchdog polls, got $pollCount", pollCount >= 5)
        assertTrue(recoveredSources.contains(MediaRecorder.AudioSource.MIC))
        assertFalse(recoveredSources.contains(MediaRecorder.AudioSource.VOICE_COMMUNICATION))
        controller.destroy()
    }

    @Test
    fun micSourceOrder_respectsConfiguredSourceIndependentOfDualMic_andRemembersSessionWorkingSource() {
        val encoder = AudioEncoder(rtmpClient = RtmpClient())
        // Default AUTO -> VOICE_RECOGNITION with MIC fallback regardless of Dual Mic flag
        assertEquals(
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC),
            encoder.buildMicSourcePriorityOrder(useDualMicSourceOrder = true)
        )
        assertEquals(
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC),
            encoder.buildMicSourcePriorityOrder(useDualMicSourceOrder = false)
        )
        assertEquals(
            listOf(
                MediaRecorder.AudioSource.UNPROCESSED,
                MediaRecorder.AudioSource.MIC
            ),
            encoder.buildMicSourcePriorityOrder(
                useDualMicSourceOrder = true,
                preferredMicSource = MediaRecorder.AudioSource.UNPROCESSED
            )
        )
        // VOICE_COMMUNICATION is never permitted even if passed as preferred source
        assertFalse(
            encoder.buildMicSourcePriorityOrder(
                useDualMicSourceOrder = true,
                preferredMicSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION
            ).contains(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        )

        val engine = RtmpStreamEngine.getInstance(context)
        engine.markWorkingMicSourceForSession(MediaRecorder.AudioSource.UNPROCESSED)
        assertEquals(MediaRecorder.AudioSource.UNPROCESSED, engine.getSessionWorkingMicSource())
        engine.markWorkingMicSourceForSession(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        assertEquals(MediaRecorder.AudioSource.MIC, engine.getSessionWorkingMicSource())
    }

    @Test
    fun dualMicServiceConnectsMidStream_recreatesStaleAudioRecordUsingConfiguredSource() {
        val createdSources = mutableListOf<Int>()
        val encoder = AudioEncoder(
            rtmpClient = RtmpClient(),
            micHandleFactory = { audioSource, _, _, _ ->
                createdSources.add(audioSource)
                object : AudioEncoder.MicCaptureHandle {
                    override val state: Int = AudioRecord.STATE_INITIALIZED
                    override val audioSessionId: Int = 900 + createdSources.size
                    override val audioSource: Int = audioSource
                    override fun startRecording() {}
                    override fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int = 0
                    override fun getTimestamp(outTimestamp: AudioTimestamp, timebase: Int): Int =
                        AudioRecord.ERROR_INVALID_OPERATION
                    override fun stop() {}
                    override fun release() {}
                }
            }
        )
        val isRecordingField = AudioEncoder::class.java.getDeclaredField("isRecording").apply { isAccessible = true }
        val micChannelConfigField = AudioEncoder::class.java.getDeclaredField("micChannelConfig").apply { isAccessible = true }
        val micMinBufField = AudioEncoder::class.java.getDeclaredField("micMinBufferSize").apply { isAccessible = true }
        micChannelConfigField.setInt(encoder, AudioFormat.CHANNEL_IN_MONO)
        micMinBufField.setInt(encoder, 2048)
        isRecordingField.setBoolean(encoder, true)

        // Initially created with dualMicActive = false (accessibility service wasn't connected yet)
        assertTrue(encoder.recreateMicAudioRecord(MediaRecorder.AudioSource.MIC, dualMicActive = false))
        assertFalse(encoder.isMicCreatedWithDualMicActive())

        val engine = RtmpStreamEngine.getInstance(context)
        engine.setMicSourcePreference(com.zerolag.livestudio.data.models.MicSourcePreference.VOICE_RECOGNITION)
        val audioEncoderField = RtmpStreamEngine::class.java.getDeclaredField("audioEncoder").apply { isAccessible = true }
        audioEncoderField.set(engine, encoder)
        assertTrue(engine.hasStaleMicForDualMic())

        runBlocking { StudioPreferences(context).setDualMicEnabled(true) }
        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()
        val chosen = service.recreateMicForDualMicServiceConnected(engine)

        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, chosen)
        assertTrue(encoder.isMicCreatedWithDualMicActive())
        assertFalse(engine.hasStaleMicForDualMic())
        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, engine.getMicAudioSource())
        assertEquals(
            listOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_RECOGNITION),
            createdSources
        )
        encoder.stop()
        controller.destroy()
    }

    @Test
    fun dualMicAccessibilityLifecycle_logsConnectAndUnbindAndAppearsInSessionReportTimeline() {
        StreamDiagnosticLogger.clear()
        val controller = Robolectric.buildService(DualMicAccessibilityService::class.java).create()
        val service = controller.get()

        val onConnected = DualMicAccessibilityService::class.java.getDeclaredMethod("onServiceConnected")
        onConnected.isAccessible = true
        onConnected.invoke(service)
        assertTrue(DualMicAccessibilityService.isServiceConnected.value)

        service.onUnbind(null)
        assertFalse(DualMicAccessibilityService.isServiceConnected.value)

        val diagText = StreamDiagnosticLogger.exportLogText()
        assertTrue(diagText.contains("DUAL_MIC_SERVICE_CONNECTED"))
        assertTrue(diagText.contains("DUAL_MIC_SERVICE_DISCONNECTED"))

        val report = SessionReportGenerator.buildReport(context)
        assertTrue(report.fullText.contains("Dual Mic service connected"))
        assertTrue(report.fullText.contains("Dual Mic service disconnected"))
        controller.destroy()
    }

    @Test
    fun micSilenceRecovery_enforcesMax2AttemptsPer60sWindow_andResetsAfter60s(): Unit = runBlocking {
        StreamDiagnosticLogger.clear()
        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()
        service.micRecoveryGapMsForTest = 5L
        service.resetMicRecoveryQuotaForTest()

        var fakeWallMs = 10_000L
        service.micRecoveryWallTimeMsProvider = { fakeWallMs }

        val silenced = listOf(
            LiveStreamService.Companion.RecordingConfigSnapshot(
                clientAudioSessionId = 101,
                clientAudioSource = MediaRecorder.AudioSource.MIC,
                isClientSilenced = true
            )
        )
        val unsilenced = listOf(
            LiveStreamService.Companion.RecordingConfigSnapshot(
                clientAudioSessionId = 101,
                clientAudioSource = MediaRecorder.AudioSource.VOICE_RECOGNITION,
                isClientSilenced = false
            )
        )

        val attempted = mutableListOf<Int>()

        // 1st silence -> uses 1 attempt (recovers immediately)
        service.processRecordingSnapshots(
            snapshots = silenced,
            isStreamLive = true,
            isDualMicPrefEnabled = true,
            isDualMicAccessibilityOn = true,
            ownSessionIds = setOf(101),
            ownMicSessionId = 101,
            internalSessionId = -1,
            recreateMicAction = { src -> attempted.add(src); true },
            isStillLiveProvider = { true },
            isStillSilencedProvider = { false }
        )!!.join()
        assertEquals(1, attempted.size)

        // Reset silenced state via unsilenced snapshot, then trigger 2nd silence at +10s -> uses 2nd attempt
        service.processRecordingSnapshots(
            snapshots = unsilenced,
            isStreamLive = true,
            isDualMicPrefEnabled = true,
            isDualMicAccessibilityOn = true,
            ownSessionIds = setOf(101),
            ownMicSessionId = 101,
            internalSessionId = -1,
            recreateMicAction = { false }
        )
        fakeWallMs = 20_000L
        service.processRecordingSnapshots(
            snapshots = silenced,
            isStreamLive = true,
            isDualMicPrefEnabled = true,
            isDualMicAccessibilityOn = true,
            ownSessionIds = setOf(101),
            ownMicSessionId = 101,
            internalSessionId = -1,
            recreateMicAction = { src -> attempted.add(src); true },
            isStillLiveProvider = { true },
            isStillSilencedProvider = { false }
        )!!.join()
        assertEquals(2, attempted.size)

        // 3rd silence within 60s window (+30s total) -> MUST be rate-limited (no 3rd recreate)
        service.processRecordingSnapshots(
            snapshots = unsilenced,
            isStreamLive = true,
            isDualMicPrefEnabled = true,
            isDualMicAccessibilityOn = true,
            ownSessionIds = setOf(101),
            ownMicSessionId = 101,
            internalSessionId = -1,
            recreateMicAction = { false }
        )
        fakeWallMs = 40_000L
        val blockedJob = service.processRecordingSnapshots(
            snapshots = silenced,
            isStreamLive = true,
            isDualMicPrefEnabled = true,
            isDualMicAccessibilityOn = true,
            ownSessionIds = setOf(101),
            ownMicSessionId = 101,
            internalSessionId = -1,
            recreateMicAction = { src -> attempted.add(src); true },
            isStillLiveProvider = { true },
            isStillSilencedProvider = { true }
        )
        assertNull(blockedJob)
        assertEquals(2, attempted.size)
        assertTrue(StreamDiagnosticLogger.exportLogText().contains("MIC_RECOVERY_RATE_LIMITED"))

        // Advance past 60s from 1st attempt (t = 71_000L) -> 1 slot expired, recovery allowed again
        fakeWallMs = 71_000L
        service.processRecordingSnapshots(
            snapshots = silenced,
            isStreamLive = true,
            isDualMicPrefEnabled = true,
            isDualMicAccessibilityOn = true,
            ownSessionIds = setOf(101),
            ownMicSessionId = 101,
            internalSessionId = -1,
            recreateMicAction = { src -> attempted.add(src); true },
            isStillLiveProvider = { true },
            isStillSilencedProvider = { false }
        )!!.join()
        assertEquals(3, attempted.size)

        controller.destroy()
    }

    @Test
    fun dualMicServiceConnectAndDisconnect_hotRefreshesMicOnlyWithDebounce_leavingVideoAndRtmpUntouched(): Unit = runBlocking {
        StreamDiagnosticLogger.clear()
        val prefs = StudioPreferences(context)
        prefs.setDualMicEnabled(true)
        DualMicAccessibilityService.setServiceConnectedForTest(false)

        val engine = RtmpStreamEngine.getInstance(context)
        val createdSources = mutableListOf<Int>()
        val encoder = AudioEncoder(
            rtmpClient = engine.rtmpClient,
            micHandleFactory = { source, _, _, _ ->
                createdSources.add(source)
                object : AudioEncoder.MicCaptureHandle {
                    override val audioSessionId: Int = 500 + createdSources.size
                    override val audioSource: Int = source
                    override val state: Int = AudioRecord.STATE_INITIALIZED
                    override fun startRecording() {}
                    override fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int = 0
                    override fun getTimestamp(outTimestamp: AudioTimestamp, timebase: Int): Int = AudioRecord.ERROR_INVALID_OPERATION
                    override fun stop() {}
                    override fun release() {}
                }
            }
        )
        AudioEncoder::class.java.getDeclaredField("micChannelConfig").apply { isAccessible = true }
            .setInt(encoder, AudioFormat.CHANNEL_IN_STEREO)
        AudioEncoder::class.java.getDeclaredField("micMinBufferSize").apply { isAccessible = true }
            .setInt(encoder, 2048)
        AudioEncoder::class.java.getDeclaredField("isRecording").apply { isAccessible = true }
            .setBoolean(encoder, true)
        assertTrue(encoder.recreateMicAudioRecord(MediaRecorder.AudioSource.MIC, dualMicActive = false))

        RtmpStreamEngine::class.java.getDeclaredField("audioEncoder").apply { isAccessible = true }
            .set(engine, encoder)
        engine.rtmpClient.markPublishedForTest()

        var fakeClockMs = 10_000L
        engine.elapsedMillisProviderForTest = { fakeClockMs }
        engine.micRecreateDebounceMsForTest = 3_000L

        // Connect accessibility service while stream is live -> recreates ONLY mic with configured AUTO (VOICE_RECOGNITION) source
        engine.onDualMicAccessibilityChanged(true)
        kotlinx.coroutines.delay(80L)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)
        assertEquals(MediaRecorder.AudioSource.VOICE_RECOGNITION, createdSources.last())
        assertTrue(StreamDiagnosticLogger.exportLogText().contains("MIC_RECREATED"))

        // Rapid toggle within 3s debounce window -> debounced until elapsed >= 3s (cancelled if toggled again)
        fakeClockMs = 10_500L
        val countAfterFirst = createdSources.size
        engine.onDualMicAccessibilityChanged(false)
        kotlinx.coroutines.delay(50L)
        assertEquals("Rapid change within 3s must be debounced", countAfterFirst, createdSources.size)

        // Cancel pending and advance past 3s -> executes cleanly for disconnect without crashing or stopping stream
        fakeClockMs = 13_500L
        engine.onDualMicAccessibilityChanged(true)
        fakeClockMs = 14_000L
        engine.onDualMicAccessibilityChanged(false)
        kotlinx.coroutines.delay(80L)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)
        assertTrue(createdSources.size > countAfterFirst)

        encoder.stop()
        engine.rtmpClient.stopPublishing()
        RtmpStreamEngine::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, null)
    }

    @Test
    fun micSilenceRecovery_keepsWorkingWhenDualMicAccessibilityServiceDisconnectsMidStream(): Unit = runBlocking {
        StreamDiagnosticLogger.clear()
        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()
        service.micRecoveryGapMsForTest = 5L
        service.resetMicRecoveryQuotaForTest()

        val silenced = listOf(
            LiveStreamService.Companion.RecordingConfigSnapshot(
                clientAudioSessionId = 202,
                clientAudioSource = MediaRecorder.AudioSource.MIC,
                isClientSilenced = true
            )
        )
        val attempted = mutableListOf<Int>()
        service.processRecordingSnapshots(
            snapshots = silenced,
            isStreamLive = true,
            isDualMicPrefEnabled = true,
            isDualMicAccessibilityOn = false, // disconnected mid-stream!
            ownSessionIds = setOf(202),
            ownMicSessionId = 202,
            internalSessionId = -1,
            recreateMicAction = { src -> attempted.add(src); true },
            isStillLiveProvider = { true },
            isStillSilencedProvider = { false }
        )!!.join()

        assertTrue("Silence recovery must still work when Dual Mic service disconnects", attempted.isNotEmpty())
        controller.destroy()
    }

    @Test
    fun liveStreamService_respectsDualMicPrefOffEvenWhenAccessibilityServiceIsConnected() = runBlocking {
        val prefs = StudioPreferences(context)
        prefs.setDualMicEnabled(false)
        DualMicAccessibilityService.setServiceConnectedForTest(true)

        val controller = Robolectric.buildService(LiveStreamService::class.java).create()
        val service = controller.get()

        // Even with AccessibilityService connected, pref OFF means Dual Mic is NOT active
        assertFalse(service.isDualMicAccessibilityActive())

        // Enabling pref makes BOTH true -> active
        prefs.setDualMicEnabled(true)
        assertTrue(service.isDualMicAccessibilityActive())

        // Turning pref OFF again disables Dual Mic immediately
        prefs.setDualMicEnabled(false)
        assertFalse(service.isDualMicAccessibilityActive())

        // When pref is OFF and stream is live with dual-mic-created AudioRecord, service connect recreates in standard single-mic mode
        val engine = RtmpStreamEngine.getInstance(context)
        val dualActiveArgs = mutableListOf<Boolean>()
        val encoder = AudioEncoder(
            rtmpClient = engine.rtmpClient,
            micHandleFactory = { audioSource, _, _, _ ->
                object : AudioEncoder.MicCaptureHandle {
                    override val state: Int = AudioRecord.STATE_INITIALIZED
                    override val audioSessionId: Int = 990
                    override val audioSource: Int = audioSource
                    override fun startRecording() {}
                    override fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int = 0
                    override fun getTimestamp(outTimestamp: AudioTimestamp, timebase: Int): Int =
                        AudioRecord.ERROR_INVALID_OPERATION
                    override fun stop() {}
                    override fun release() {}
                }
            }
        )
        AudioEncoder::class.java.getDeclaredField("micChannelConfig").apply { isAccessible = true }
            .setInt(encoder, AudioFormat.CHANNEL_IN_MONO)
        AudioEncoder::class.java.getDeclaredField("micMinBufferSize").apply { isAccessible = true }
            .setInt(encoder, 2048)
        AudioEncoder::class.java.getDeclaredField("isRecording").apply { isAccessible = true }
            .setBoolean(encoder, true)
        assertTrue(encoder.recreateMicAudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, dualMicActive = true))
        assertTrue(encoder.isMicCreatedWithDualMicActive())

        RtmpStreamEngine::class.java.getDeclaredField("audioEncoder").apply { isAccessible = true }
            .set(engine, encoder)
        assertNull(service.recreateMicForDualMicServiceConnected(engine))
        assertFalse("Mic must be recreated in standard single-mic mode when pref is OFF", encoder.isMicCreatedWithDualMicActive())
        dualActiveArgs.add(encoder.isMicCreatedWithDualMicActive())
        assertEquals(listOf(false), dualActiveArgs)

        encoder.stop()
        controller.destroy()
        DualMicAccessibilityService.setServiceConnectedForTest(false)
    }
}
