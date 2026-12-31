package com.zerolag.livestudio.audio

import android.app.Application
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.ui.theme.KuLiveTheme
import com.zerolag.livestudio.data.backup.BackupImportMode
import com.zerolag.livestudio.data.backup.BackupManager
import com.zerolag.livestudio.data.database.AppDatabase
import com.zerolag.livestudio.data.models.AudioEffectAttachStatus
import com.zerolag.livestudio.data.models.EchoCancellationMode
import com.zerolag.livestudio.data.models.StreamState
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.encoder.AudioEncoder
import com.zerolag.livestudio.streaming.encoder.AudioSoftLimiter
import com.zerolag.livestudio.streaming.encoder.EchoDucker
import com.zerolag.livestudio.streaming.encoder.MicAgc
import com.zerolag.livestudio.streaming.encoder.NoiseGateExpander
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.streaming.service.RemoteControlServer
import com.zerolag.livestudio.streaming.service.buildRemoteControlHtml
import com.zerolag.livestudio.ui.components.DualMicCard
import com.zerolag.livestudio.ui.components.formatDualMicDiagnosticsText
import com.zerolag.livestudio.ui.screens.AudioMixerScreen
import com.zerolag.livestudio.ui.screens.GeneralSettingsScreen
import com.zerolag.livestudio.ui.viewmodel.StreamViewModel
import com.zerolag.livestudio.util.AudioGlitchLogger
import com.zerolag.livestudio.util.SessionReportGenerator
import com.zerolag.livestudio.util.StreamDiagnosticLogger
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EchoAndGlitchFeaturesTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Application

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        AudioGlitchLogger.wallTimeProvider = { System.currentTimeMillis() }
        AudioGlitchLogger.isEnabled = true
        AudioGlitchLogger.clear()
        StreamDiagnosticLogger.clearSessionSecrets()
        SessionReportGenerator.clearAllReports(context)
        runBlocking {
            val prefs = StudioPreferences(context)
            prefs.setEchoCancellationMode(EchoCancellationMode.AUTO)
            prefs.setAudioGlitchLogEnabled(true)
            prefs.setMicVolume(1.0f)
        }
        resetEngineSingleton()
    }

    @After
    fun tearDown() {
        AudioGlitchLogger.wallTimeProvider = { System.currentTimeMillis() }
        AudioGlitchLogger.isEnabled = true
        AudioGlitchLogger.clear()
        StreamDiagnosticLogger.clearSessionSecrets()
        SessionReportGenerator.clearAllReports(context)
        resetEngineSingleton()
    }

    private fun resetEngineSingleton() {
        val instanceField = RtmpStreamEngine::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
        instanceField.set(null, null)
    }

    private fun fakeRemoteSession(
        server: RemoteControlServer,
        uri: String,
        method: NanoHTTPD.Method = NanoHTTPD.Method.GET,
        headers: Map<String, String> = emptyMap(),
        jsonBody: String? = null
    ): NanoHTTPD.IHTTPSession {
        return object : NanoHTTPD.IHTTPSession {
            private val hdrs = HashMap(headers).apply { put("remote-addr", "192.168.1.50") }
            private val prms = HashMap<String, String>()
            override fun execute() {}
            override fun getCookies(): NanoHTTPD.CookieHandler = server.CookieHandler(hdrs)
            override fun getHeaders(): MutableMap<String, String> = hdrs
            override fun getInputStream(): InputStream = ByteArrayInputStream((jsonBody ?: "").toByteArray())
            override fun getMethod(): NanoHTTPD.Method = method
            override fun getParms(): MutableMap<String, String> = prms
            override fun getParameters(): MutableMap<String, MutableList<String>> = mutableMapOf()
            override fun getQueryParameterString(): String = ""
            override fun getUri(): String = uri
            override fun parseBody(files: MutableMap<String, String>) {
                if (jsonBody != null) files["postData"] = jsonBody
            }
            override fun getRemoteIpAddress(): String = "192.168.1.50"
            override fun getRemoteHostName(): String = "192.168.1.50"
        }
    }

    @Test
    fun preferencesAndLegacyBackupImport_defaultAutoAndIgnoreMissingAudioKeys() = runBlocking {
        val prefs = StudioPreferences(context)
        assertEquals(EchoCancellationMode.AUTO, prefs.getEchoCancellationModeSync())
        assertEquals(EchoCancellationMode.AUTO, prefs.echoCancellationMode.first())
        assertEquals(EchoCancellationMode.AUTO, EchoCancellationMode.fromString("STANDARD"))
        assertEquals(EchoCancellationMode.OFF, EchoCancellationMode.AUTO.resolveForExternalAudioRoute(hasExternalAudioOutput = true))
        assertEquals(EchoCancellationMode.STRONG, EchoCancellationMode.AUTO.resolveForExternalAudioRoute(hasExternalAudioOutput = false))
        assertFalse(prefs.isDebugStressModeEnabledSync())
        assertTrue(prefs.isAudioGlitchLogEnabledSync())
        assertTrue(prefs.audioGlitchLogEnabled.first())
        assertEquals(1.0f, prefs.getMicVolumeSync(), 0.001f)
        assertEquals(1.0f, prefs.micVolume.first(), 0.001f)

        // Update values (clamped 0f..3f) & round-trip export
        prefs.setEchoCancellationMode(EchoCancellationMode.STRONG)
        prefs.setAudioGlitchLogEnabled(false)
        prefs.setMicVolume(1.8f)
        assertEquals(EchoCancellationMode.STRONG, prefs.getEchoCancellationModeSync())
        assertFalse(prefs.isAudioGlitchLogEnabledSync())
        assertEquals(1.8f, prefs.getMicVolumeSync(), 0.001f)
        prefs.setMicVolume(2.6f)
        assertEquals(2.6f, prefs.getMicVolumeSync(), 0.001f)
        prefs.setMicVolume(3.6f)
        assertEquals(3.0f, prefs.getMicVolumeSync(), 0.001f)
        prefs.setMicVolume(1.8f)

        // Legacy backup without echoCancellationMode / audioGlitchLogEnabled / micVolume must import cleanly
        val legacyJson = """
            {
              "backupVersion": 1,
              "appVersion": "1.0",
              "scenes": [
                {
                  "name": "Legacy Scene",
                  "displayOrder": 0,
                  "isDefault": true,
                  "sources": []
                }
              ],
              "appSettings": {
                "floatingControlsEnabled": true,
                "showOverlayInStream": true,
                "screenScaleMode": "FIT",
                "freezeScreenInStudio": false,
                "captureSafeNotificationMode": false,
                "remoteLiveViewEnabled": false,
                "remoteStopAllowed": false,
                "safeVideoMode": false,
                "pauseScreenScaleMode": "FIT",
                "debugStressMode": false,
                "dualMicEnabled": false
              }
            }
        """.trimIndent()
        val parsed = BackupManager.parseAndValidateBackup(legacyJson)
        assertNull(parsed.appSettings?.echoCancellationMode)
        assertNull(parsed.appSettings?.audioGlitchLogEnabled)
        assertNull(parsed.appSettings?.micVolume)

        val db = AppDatabase.getInstance(context)
        val importResult = BackupManager.importBackup(
            context = context,
            parsedBackup = parsed,
            mode = BackupImportMode.REPLACE_ALL,
            database = db,
            studioPrefs = prefs
        )
        assertEquals(1, importResult.importedSceneCount)
        // Missing keys remain untouched / don't crash
        assertEquals(EchoCancellationMode.STRONG, prefs.getEchoCancellationModeSync())

        val exported = BackupManager.exportBackup(context, database = db, studioPrefs = prefs)
        val reParsed = BackupManager.parseAndValidateBackup(exported.jsonString)
        assertEquals(EchoCancellationMode.STRONG, reParsed.appSettings?.echoCancellationMode)
        assertEquals(false, reParsed.appSettings?.audioGlitchLogEnabled)
        assertEquals(1.8f, reParsed.appSettings?.micVolume ?: 0f, 0.01f)
    }

    @Test
    fun audioEncoder_attachesReleasesAndReattachesAecAndNsSafely_preservingDualMicOrder() {
        var nextSessionId = 800
        val createdSources = mutableListOf<Int>()
        var aecEnabledCalls = 0
        var aecReleaseCalls = 0
        var nsEnabledCalls = 0
        var nsReleaseCalls = 0

        var aecModeBehavior = "ATTACH" // ATTACH, UNAVAILABLE, THROW
        var nsModeBehavior = "ATTACH"  // ATTACH, UNAVAILABLE, FAILED

        val encoder = AudioEncoder(
            rtmpClient = RtmpClient(),
            micHandleFactory = { audioSource, _, _, _ ->
                createdSources.add(audioSource)
                val sid = ++nextSessionId
                object : AudioEncoder.MicCaptureHandle {
                    override val state: Int = AudioRecord.STATE_INITIALIZED
                    override val audioSessionId: Int = sid
                    override val audioSource: Int = audioSource
                    override fun startRecording() {}
                    override fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int = sizeInBytes
                    override fun getTimestamp(outTimestamp: AudioTimestamp, timebase: Int): Int = AudioRecord.ERROR_INVALID_OPERATION
                    override fun stop() {}
                    override fun release() {}
                }
            },
            aecConnector = { _ ->
                when (aecModeBehavior) {
                    "ATTACH" -> AudioEncoder.AudioEffectAttachOutcome(
                        handle = object : AudioEncoder.AudioEffectHandle {
                            override fun setEnabled(enabled: Boolean): Int = 0
                            override fun release() { aecReleaseCalls++ }
                        }.also { aecEnabledCalls++ },
                        status = AudioEffectAttachStatus.ATTACHED
                    )
                    "UNAVAILABLE" -> AudioEncoder.AudioEffectAttachOutcome(null, AudioEffectAttachStatus.NOT_AVAILABLE)
                    else -> throw RuntimeException("OEM AEC crash")
                }
            },
            nsConnector = { _ ->
                when (nsModeBehavior) {
                    "ATTACH" -> AudioEncoder.AudioEffectAttachOutcome(
                        handle = object : AudioEncoder.AudioEffectHandle {
                            override fun setEnabled(enabled: Boolean): Int = 0
                            override fun release() { nsReleaseCalls++ }
                        }.also { nsEnabledCalls++ },
                        status = AudioEffectAttachStatus.ATTACHED
                    )
                    "UNAVAILABLE" -> AudioEncoder.AudioEffectAttachOutcome(null, AudioEffectAttachStatus.NOT_AVAILABLE)
                    else -> AudioEncoder.AudioEffectAttachOutcome(null, AudioEffectAttachStatus.FAILED)
                }
            }
        )

        // Verify default AUTO mic source prioritizes VOICE_RECOGNITION -> MIC fallback, independent of Dual Mic toggle, and never uses VOICE_COMMUNICATION
        assertEquals(
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC),
            encoder.buildMicSourcePriorityOrder(useDualMicSourceOrder = true)
        )
        val vrOrder = encoder.buildMicSourcePriorityOrder(
            useDualMicSourceOrder = true,
            preferredMicSource = MediaRecorder.AudioSource.VOICE_RECOGNITION
        )
        assertEquals(
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC),
            vrOrder
        )
        assertEquals(
            vrOrder,
            encoder.buildMicSourcePriorityOrder(
                useDualMicSourceOrder = false,
                preferredMicSource = MediaRecorder.AudioSource.VOICE_RECOGNITION
            )
        )
        assertFalse(vrOrder.contains(MediaRecorder.AudioSource.VOICE_COMMUNICATION))
        assertEquals(MediaRecorder.AudioSource.MIC, encoder.sanitizeMicAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION))

        // Enable recording state via reflection (same pattern as DualMicAccessibilityTest)
        AudioEncoder::class.java.getDeclaredField("isRecording").apply { isAccessible = true }.setBoolean(encoder, true)
        AudioEncoder::class.java.getDeclaredField("micChannelConfig").apply { isAccessible = true }.setInt(encoder, AudioFormat.CHANNEL_IN_MONO)
        AudioEncoder::class.java.getDeclaredField("micMinBufferSize").apply { isAccessible = true }.setInt(encoder, 2048)

        // 1. AUTO mode with external earphone/BT connected -> resolves to OFF (skips both AEC and NS)
        encoder.setExternalAudioOutputConnected(true)
        encoder.setEchoCancellationMode(EchoCancellationMode.AUTO)
        assertEquals(EchoCancellationMode.OFF, encoder.getEffectiveEchoCancellationMode())
        assertTrue(encoder.recreateMicAudioRecord(MediaRecorder.AudioSource.MIC))
        assertEquals(AudioEffectAttachStatus.NOT_AVAILABLE, encoder.aecStatus.value)
        assertEquals(AudioEffectAttachStatus.NOT_AVAILABLE, encoder.nsStatus.value)
        assertEquals(0, aecEnabledCalls)
        assertEquals(0, nsEnabledCalls)
        assertEquals(0, aecReleaseCalls)

        // 2. AUTO mode on loudspeaker (no external earphone/BT) + Dual Mic recovery -> resolves to STRONG (attaches BOTH AEC and NS)
        encoder.setExternalAudioOutputConnected(false)
        assertEquals(EchoCancellationMode.STRONG, encoder.getEffectiveEchoCancellationMode())
        assertEquals(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            encoder.recreateMicWithPriorityOrder(vrOrder, dualMicActive = true)
        )
        assertEquals(0, aecReleaseCalls)
        assertEquals(0, nsReleaseCalls)
        assertEquals(1, aecEnabledCalls)
        assertEquals(1, nsEnabledCalls)
        assertEquals(AudioEffectAttachStatus.ATTACHED, encoder.aecStatus.value)
        assertEquals(AudioEffectAttachStatus.ATTACHED, encoder.nsStatus.value)

        // 3. Throwing / unavailable / failed connectors -> do NOT crash and record accurate status
        aecModeBehavior = "THROW"
        nsModeBehavior = "FAILED"
        assertTrue(encoder.recreateMicAudioRecord(MediaRecorder.AudioSource.UNPROCESSED))
        assertEquals(1, aecReleaseCalls)
        assertEquals(1, nsReleaseCalls)
        assertEquals(AudioEffectAttachStatus.FAILED, encoder.aecStatus.value)
        assertEquals(AudioEffectAttachStatus.FAILED, encoder.nsStatus.value)

        aecModeBehavior = "UNAVAILABLE"
        nsModeBehavior = "UNAVAILABLE"
        assertTrue(encoder.recreateMicAudioRecord(MediaRecorder.AudioSource.MIC))
        assertEquals(AudioEffectAttachStatus.NOT_AVAILABLE, encoder.aecStatus.value)
        assertEquals(AudioEffectAttachStatus.NOT_AVAILABLE, encoder.nsStatus.value)

        // 4. Stop releases any attached effects cleanly
        aecModeBehavior = "ATTACH"
        nsModeBehavior = "ATTACH"
        encoder.setEchoCancellationMode(EchoCancellationMode.STRONG)
        assertTrue(encoder.recreateMicAudioRecord(MediaRecorder.AudioSource.MIC))
        assertEquals(2, aecEnabledCalls)
        encoder.stop()
        assertEquals(2, aecReleaseCalls)
        assertEquals(2, nsReleaseCalls)
    }

    @Test
    fun echoDucker_ducksStrongModeSmoothlyAndSkipsWhenUserSpeaksLouder() {
        val ducker = EchoDucker()

        // Teammate voice active on internal audio (0.12 RMS), user quiet on mic (0.01 RMS) -> smooth attack (~10ms)
        var g = ducker.updateForChunk(micRmsNormalized = 0.01f, internalRmsNormalized = 0.12f, chunkDurationMs = 20f, enabled = true)
        assertTrue("Expected rapid attack drop below 0.5, got $g", g < 0.5f)

        repeat(4) {
            g = ducker.updateForChunk(micRmsNormalized = 0.01f, internalRmsNormalized = 0.12f, chunkDurationMs = 20f, enabled = true)
        }
        assertEquals(EchoDucker.DUCK_GAIN_12DB, g, 0.02f)

        // Teammate stops speaking -> smooth ~250ms release
        val afterOneReleaseChunk = ducker.updateForChunk(micRmsNormalized = 0.01f, internalRmsNormalized = 0.001f, chunkDurationMs = 20f, enabled = true)
        assertTrue("Release should be gradual, got $afterOneReleaseChunk", afterOneReleaseChunk in g..0.4f)
        repeat(40) {
            g = ducker.updateForChunk(micRmsNormalized = 0.01f, internalRmsNormalized = 0.001f, chunkDurationMs = 20f, enabled = true)
        }
        assertTrue("Expected full recovery near 1.0, got $g", g > 0.96f)

        // User speaks clearly louder than internal voice -> must NOT duck
        ducker.reset()
        repeat(6) {
            g = ducker.updateForChunk(micRmsNormalized = 0.30f, internalRmsNormalized = 0.12f, chunkDurationMs = 20f, enabled = true)
        }
        assertEquals(1.0f, g, 0.001f)
    }

    @Test
    fun micSoftLimiter_linearBelowKneeAndBoundedUpTo300Percent() {
        // <= 100% stays strictly linear
        assertEquals(1000f, AudioSoftLimiter.applyGainWithSoftLimiter(2000, 0.5f), 0.01f)
        assertEquals(15000f, AudioSoftLimiter.applyGainWithSoftLimiter(15000, 1.0f), 0.01f)

        // Above 100% boost at modest level (within 0.75 FS knee) remains exact linear gain
        assertEquals(12000f, AudioSoftLimiter.applyGainWithSoftLimiter(4000, 3.0f), 0.1f)

        // Moderate signal at 300% smoothly compresses inside linear+headroom band (12000*3 = 36000 -> ~31818)
        val modGainPeak = AudioSoftLimiter.applyGainWithSoftLimiter(12000, 3.0f)
        assertTrue("Expected smooth compression below 32768, got $modGainPeak", modGainPeak in 28000f..32767f)

        // Loud signal at 300% smoothly soft-limits strictly inside (-32768, 32768) without harsh wrap/clip
        val highGainPeak = AudioSoftLimiter.applyGainWithSoftLimiter(30000, 3.0f)
        assertTrue("Expected soft-limited positive peak between 28000 and 32768, got $highGainPeak", highGainPeak in 28000f..32768f && highGainPeak < 32768f)

        val negGainPeak = AudioSoftLimiter.applyGainWithSoftLimiter(-32000, 3.0f)
        assertTrue("Expected soft-limited negative peak between -32768 and -28000, got $negGainPeak", negGainPeak in -32768f..-28000f && abs(negGainPeak) < 32768f)
    }

    @Test
    fun liveEchoCancellationChange_triggersDebouncedMicRecreateWithoutDroppingStream() = runBlocking {
        val engine = RtmpStreamEngine.getInstance(context)
        engine.micRecreateDebounceMsForTest = 3000L
        val stateField = RtmpClient::class.java.getDeclaredField("_streamState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(engine.rtmpClient) as MutableStateFlow<StreamState>
        mutableState.value = StreamState.LIVE

        val createdSources = mutableListOf<Int>()
        val ae = AudioEncoder(
            rtmpClient = engine.rtmpClient,
            micHandleFactory = { source, _, _, _ ->
                createdSources.add(source)
                object : AudioEncoder.MicCaptureHandle {
                    override val state: Int = AudioRecord.STATE_INITIALIZED
                    override val audioSessionId: Int = 901
                    override val audioSource: Int = source
                    override fun startRecording() {}
                    override fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int = 0
                    override fun getTimestamp(outTimestamp: AudioTimestamp, timebase: Int): Int = AudioRecord.ERROR_INVALID_OPERATION
                    override fun stop() {}
                    override fun release() {}
                }
            },
            aecConnector = {
                AudioEncoder.AudioEffectAttachOutcome(
                    handle = object : AudioEncoder.AudioEffectHandle {
                        override fun setEnabled(enabled: Boolean): Int = 0
                        override fun release() {}
                    },
                    status = AudioEffectAttachStatus.ATTACHED
                )
            },
            nsConnector = {
                AudioEncoder.AudioEffectAttachOutcome(null, AudioEffectAttachStatus.NOT_AVAILABLE)
            }
        )
        AudioEncoder::class.java.getDeclaredField("isRecording").apply { isAccessible = true }.setBoolean(ae, true)
        AudioEncoder::class.java.getDeclaredField("micChannelConfig").apply { isAccessible = true }.setInt(ae, AudioFormat.CHANNEL_IN_STEREO)
        AudioEncoder::class.java.getDeclaredField("micMinBufferSize").apply { isAccessible = true }.setInt(ae, 2048)

        val aeField = RtmpStreamEngine::class.java.getDeclaredField("audioEncoder").apply { isAccessible = true }
        aeField.set(engine, ae)

        engine.setEchoCancellationMode(EchoCancellationMode.STRONG)
        assertEquals(EchoCancellationMode.STRONG, engine.dualMicDiagnostics.value.echoCancellationMode)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)

        // Wait briefly for debounced mic recreate + diagnostics update to finish
        val deadline = System.currentTimeMillis() + 2000L
        while (
            (createdSources.isEmpty() || engine.dualMicDiagnostics.value.aecStatus != AudioEffectAttachStatus.ATTACHED) &&
            System.currentTimeMillis() < deadline
        ) {
            kotlinx.coroutines.delay(20L)
        }
        assertTrue("Expected mic recreate after live echo cancellation mode change", createdSources.isNotEmpty())
        assertEquals(AudioEffectAttachStatus.ATTACHED, engine.dualMicDiagnostics.value.aecStatus)
        assertEquals(AudioEffectAttachStatus.NOT_AVAILABLE, engine.dualMicDiagnostics.value.nsStatus)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)

        // Cleanup
        aeField.set(engine, null)
        ae.stop()
        mutableState.value = StreamState.IDLE
    }

    @Test
    fun smartAutoEchoCancellation_detectsEarphoneBluetoothRouteAndUpdatesLiveStreamWithoutDropping() = runBlocking {
        assertTrue(AudioGlitchLogger.isExternalAudioOutputDeviceType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertTrue(AudioGlitchLogger.isExternalAudioOutputDeviceType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertTrue(AudioGlitchLogger.isExternalAudioOutputDeviceType(android.media.AudioDeviceInfo.TYPE_USB_HEADSET))
        assertTrue(AudioGlitchLogger.isExternalAudioOutputDeviceType(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(AudioGlitchLogger.isExternalAudioOutputDeviceType(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertFalse(AudioGlitchLogger.isExternalAudioOutputDeviceType(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))

        val engine = RtmpStreamEngine.getInstance(context)
        engine.micRecreateDebounceMsForTest = 20L
        engine.setEchoCancellationMode(EchoCancellationMode.AUTO)

        val stateField = RtmpClient::class.java.getDeclaredField("_streamState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutableState = stateField.get(engine.rtmpClient) as MutableStateFlow<StreamState>
        mutableState.value = StreamState.LIVE

        val createdSources = mutableListOf<Int>()
        val ae = AudioEncoder(
            rtmpClient = engine.rtmpClient,
            micHandleFactory = { source, _, _, _ ->
                createdSources.add(source)
                object : AudioEncoder.MicCaptureHandle {
                    override val state: Int = AudioRecord.STATE_INITIALIZED
                    override val audioSessionId: Int = 905
                    override val audioSource: Int = source
                    override fun startRecording() {}
                    override fun read(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int): Int = 0
                    override fun getTimestamp(outTimestamp: AudioTimestamp, timebase: Int): Int = AudioRecord.ERROR_INVALID_OPERATION
                    override fun stop() {}
                    override fun release() {}
                }
            },
            aecConnector = {
                AudioEncoder.AudioEffectAttachOutcome(
                    handle = object : AudioEncoder.AudioEffectHandle {
                        override fun setEnabled(enabled: Boolean): Int = 0
                        override fun release() {}
                    },
                    status = AudioEffectAttachStatus.ATTACHED
                )
            },
            nsConnector = {
                AudioEncoder.AudioEffectAttachOutcome(
                    handle = object : AudioEncoder.AudioEffectHandle {
                        override fun setEnabled(enabled: Boolean): Int = 0
                        override fun release() {}
                    },
                    status = AudioEffectAttachStatus.ATTACHED
                )
            }
        )
        AudioEncoder::class.java.getDeclaredField("isRecording").apply { isAccessible = true }.setBoolean(ae, true)
        AudioEncoder::class.java.getDeclaredField("micChannelConfig").apply { isAccessible = true }.setInt(ae, AudioFormat.CHANNEL_IN_MONO)
        AudioEncoder::class.java.getDeclaredField("micMinBufferSize").apply { isAccessible = true }.setInt(ae, 2048)
        ae.setEchoCancellationMode(EchoCancellationMode.AUTO)

        val aeField = RtmpStreamEngine::class.java.getDeclaredField("audioEncoder").apply { isAccessible = true }
        aeField.set(engine, ae)

        // Loudspeaker (no external output) -> AUTO resolves to STRONG & attaches AEC/NS
        engine.onAudioOutputRouteChanged(hasExternalOutput = false)
        assertEquals(EchoCancellationMode.STRONG, engine.dualMicDiagnostics.value.echoCancellationMode)

        // Plugging wired earphones / connecting BT while live -> AUTO resolves to OFF & recreates mic without dropping stream
        createdSources.clear()
        engine.onAudioOutputRouteChanged(hasExternalOutput = true)
        assertEquals(EchoCancellationMode.OFF, engine.dualMicDiagnostics.value.echoCancellationMode)
        assertEquals(EchoCancellationMode.OFF, ae.getEffectiveEchoCancellationMode())
        val offDeadline = System.currentTimeMillis() + 2000L
        while (createdSources.isEmpty() && System.currentTimeMillis() < offDeadline) {
            kotlinx.coroutines.delay(20L)
        }
        assertTrue("Expected mic recreate when earphone plugged in", createdSources.isNotEmpty())
        assertEquals(AudioEffectAttachStatus.NOT_AVAILABLE, engine.dualMicDiagnostics.value.aecStatus)
        assertEquals(AudioEffectAttachStatus.NOT_AVAILABLE, engine.dualMicDiagnostics.value.nsStatus)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)

        // Unplugging earphones while live -> AUTO resolves back to STRONG & re-attaches AEC/NS
        createdSources.clear()
        engine.onAudioOutputRouteChanged(hasExternalOutput = false)
        assertEquals(EchoCancellationMode.STRONG, engine.dualMicDiagnostics.value.echoCancellationMode)
        val strongDeadline = System.currentTimeMillis() + 2000L
        while (
            (createdSources.isEmpty() || engine.dualMicDiagnostics.value.aecStatus != AudioEffectAttachStatus.ATTACHED) &&
            System.currentTimeMillis() < strongDeadline
        ) {
            kotlinx.coroutines.delay(20L)
        }
        assertTrue("Expected mic recreate when earphone unplugged", createdSources.isNotEmpty())
        assertEquals(AudioEffectAttachStatus.ATTACHED, engine.dualMicDiagnostics.value.aecStatus)
        assertEquals(AudioEffectAttachStatus.ATTACHED, engine.dualMicDiagnostics.value.nsStatus)
        assertEquals(StreamState.LIVE, engine.rtmpClient.streamState.value)

        aeField.set(engine, null)
        ae.stop()
        mutableState.value = StreamState.IDLE
    }

    @Test
    fun tunedMicAgcAndNoiseGateDefaults_preventBackgroundHissAmplification() {
        val agc = MicAgc(48000)
        assertFalse(agc.enabled)
        assertEquals(1.5f, MicAgc.MAX_GAIN_LINEAR, 0.001f)
        assertEquals(0.008f, MicAgc.SILENCE_FREEZE_RMS, 0.0001f)

        // Low room noise (< 0.008 RMS) stays frozen at unity gain even if AGC is enabled
        agc.enabled = true
        repeat(2000) {
            agc.processSample(0.003f, gateOpen = true)
        }
        assertTrue("AGC must not boost quiet room noise, gainDb=${agc.currentGainDb}", agc.currentGainDb <= 0.1f)

        val gate = NoiseGateExpander(48000)
        assertEquals(220.0f, NoiseGateExpander.RELEASE_MS, 0.01f)
        assertEquals(0.25118864f, NoiseGateExpander.FLOOR_GAIN_MINUS_12DB, 0.0001f)
        // Drive 1.25s of silence through gate -> settles smoothly at -12 dB (never -20 dB)
        var lastOut = 1.0f
        repeat(60000) {
            lastOut = gate.processSample(0.0001f)
        }
        val gainRatio = abs(lastOut / 0.0001f)
        assertEquals(NoiseGateExpander.FLOOR_GAIN_MINUS_12DB, gainRatio, 0.02f)
    }

    @Test
    fun remoteControlServer_accepts0To300PercentMicVolumeAndHtmlHasMax300() {
        val engine = RtmpStreamEngine.getInstance(context)
        val key = "RemoteAudioKey12"
        val server = RemoteControlServer(
            context = context,
            port = 8080,
            expectedKeyProvider = { key },
            allowRemoteStopProvider = { false }
        )

        val volResp = server.serve(
            fakeRemoteSession(
                server = server,
                uri = "/api/mic-volume",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{\"value\":265}"
            )
        )
        assertEquals(200, volResp.status.requestStatus)
        assertEquals(2.65f, engine.micVolume.value, 0.01f)

        val clampedResp = server.serve(
            fakeRemoteSession(
                server = server,
                uri = "/api/mic-volume",
                method = NanoHTTPD.Method.POST,
                headers = mapOf("x-key" to key),
                jsonBody = "{\"value\":500}"
            )
        )
        assertEquals(200, clampedResp.status.requestStatus)
        assertEquals(3.0f, engine.micVolume.value, 0.01f)

        val stateJson = JSONObject(
            server.serve(fakeRemoteSession(server, "/api/state", headers = mapOf("x-key" to key)))
                .data.bufferedReader().use { it.readText() }
        )
        assertEquals(300, stateJson.getInt("micVolume"))

        val html = buildRemoteControlHtml()
        assertTrue(html.contains("max=\"300\""))
    }

    @Test
    fun audioGlitchLogger_detectsEchoThrottlesCapsAt200KbRedactsSecretsAndSkipsWhenOff() {
        var nowMs = 1_732_900_000_000L
        AudioGlitchLogger.wallTimeProvider = { nowMs }
        StreamDiagnosticLogger.setSessionSecrets(
            rtmpUrl = "rtmp://user:pass@a.rtmp.youtube.com/live2",
            streamKey = "live-secret-987654"
        )
        AudioGlitchLogger.updateContext(
            micSource = "VOICE_RECOGNITION",
            echoMode = EchoCancellationMode.AUTO,
            aecStatus = AudioEffectAttachStatus.ATTACHED,
            nsStatus = AudioEffectAttachStatus.NOT_AVAILABLE,
            micVolumePercent = 180,
            internalVolumePercent = 80,
            audioRoute = "speaker",
            dualMicState = "Active"
        )

        // 1. Cross-correlation detects delayed internal->mic echo (~120ms lag)
        val totalSamples = AudioGlitchLogger.RING_CAPACITY_8K // 16000 samples @ 8 kHz = 2.0s
        val lagSamples = 960 // 120 ms @ 8 kHz
        val intSamples = FloatArray(totalSamples)
        val micSamples = FloatArray(totalSamples)
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / AudioGlitchLogger.SAMPLE_RATE_8K
            // Rich multi-tone speech-like wave so lag peak is distinct
            intSamples[i] = (0.15 * sin(2.0 * PI * 211.0 * t) +
                0.12 * sin(2.0 * PI * 373.0 * t) +
                0.10 * sin(2.0 * PI * 599.0 * t)).toFloat()
        }
        for (i in lagSamples until totalSamples) {
            micSamples[i] = intSamples[i - lagSamples] * 0.35f
        }
        val echoMatch = AudioGlitchLogger.detectEchoCrossCorrelation(micSamples, intSamples, totalSamples)
        assertNotNull("Expected delayed echo detection around 120ms", echoMatch)
        assertTrue("Expected delayMs near 120, got ${echoMatch!!.delayMs}", echoMatch.delayMs in 115..125)
        assertTrue("Expected high correlation, got ${echoMatch.correlation}", echoMatch.correlation > 0.7f)

        // 2. Context fields + redaction + 10s same-type throttle
        assertTrue(
            AudioGlitchLogger.logEvent(
                "ECHO_SUSPECTED",
                "delayMs=120 corr=0.92 url=rtmp://user:pass@a.rtmp.youtube.com/live2/live-secret-987654",
                nowMs = nowMs
            )
        )
        // Same type 5s later -> throttled
        assertFalse(AudioGlitchLogger.logEvent("ECHO_SUSPECTED", "delayMs=125 corr=0.88", nowMs = nowMs + 5_000L))
        // Different type allowed immediately
        assertTrue(AudioGlitchLogger.logEvent("AUDIO_CLIPPING", "clippedSamples=24", nowMs = nowMs + 5_000L))
        // Same type after >= 10s -> logged
        assertTrue(AudioGlitchLogger.logEvent("ECHO_SUSPECTED", "delayMs=120 corr=0.90", nowMs = nowMs + 10_500L))

        val summary = AudioGlitchLogger.getReportSummary(maxRecent = 20)
        assertEquals(2, summary.countsByType["ECHO_SUSPECTED"])
        assertEquals(1, summary.countsByType["AUDIO_CLIPPING"])
        val firstLine = summary.recentEvents.first()
        assertTrue(firstLine.contains("micSource=VOICE_RECOGNITION"))
        assertTrue(firstLine.contains("echo=Auto"))
        assertTrue(firstLine.contains("aec=attached"))
        assertTrue(firstLine.contains("ns=not available"))
        assertTrue(firstLine.contains("micVol=180%"))
        assertTrue(firstLine.contains("intVol=80%"))
        assertTrue(firstLine.contains("route=speaker"))
        assertTrue(firstLine.contains("dualMic=Active"))
        assertFalse(firstLine.contains("live-secret-987654"))
        assertFalse(firstLine.contains("pass"))

        // 3. Rolling cap <= 200 KB & Session Report "Audio events" (last 20 + counts)
        for (i in 1..600) {
            nowMs += 11_000L
            AudioGlitchLogger.logEvent(
                if (i % 2 == 0) "AUDIO_GAP" else "MIC_RECREATED",
                "idx=$i payload=${"A".repeat(450)}",
                nowMs = nowMs
            )
        }
        assertTrue(
            "Rolling buffer must stay <= 200KB, was ${AudioGlitchLogger.getCurrentLogBytes()}",
            AudioGlitchLogger.getCurrentLogBytes() <= AudioGlitchLogger.MAX_LOG_BYTES
        )

        val report = SessionReportGenerator.buildReport(context, nowMs = nowMs + 1_000L)
        val idxA = report.fullText.indexOf("A) SUMMARY")
        val idxB = report.fullText.indexOf("B) PROBABLE CAUSE")
        val idxC = report.fullText.indexOf("C) TIMELINE")
        val idxD = report.fullText.indexOf("D) HEALTH SAMPLES")
        val idxE = report.fullText.indexOf("E) LAST CRASH REPORT")
        val idxF = report.fullText.indexOf("F) RECENT BREADCRUMBS")
        val idxG = report.fullText.indexOf("G) AUDIO EVENTS")
        assertTrue(idxA in 0 until idxB)
        assertTrue(idxB < idxC && idxC < idxD && idxD < idxE && idxE < idxF && idxF < idxG)
        assertTrue(report.fullText.contains("Counts by event type:"))
        assertTrue(report.fullText.contains("ECHO_SUSPECTED=2"))
        assertTrue(report.fullText.contains("Recent events (last 20):"))
        val gSlice = report.fullText.substring(idxG)
        val recentIdxLines = gSlice.lines().filter { it.contains("| micSource=") }
        assertEquals(20, recentIdxLines.size)
        assertFalse(report.fullText.contains("live-secret-987654"))
        assertTrue(report.fullText.toByteArray(Charsets.UTF_8).size <= SessionReportGenerator.MAX_REPORT_BYTES)

        // Clear all reports clears AudioGlitchLogger too
        SessionReportGenerator.clearAllReports(context)
        assertFalse(AudioGlitchLogger.hasEntries())

        // 4. When OFF -> no checks or logging run
        AudioGlitchLogger.isEnabled = false
        AudioGlitchLogger.reportReadErrorFromEncoder(-3)
        AudioGlitchLogger.runPeriodicBackgroundCheck(
            isLiveUnpaused = true,
            isMicMuted = false,
            isInternalMuted = false,
            hasInternalCapture = true,
            nowMs = nowMs + 20_000L
        )
        assertFalse(AudioGlitchLogger.logEvent("AUDIO_CLIPPING", "shouldNotLog", nowMs = nowMs + 21_000L))
        assertFalse(AudioGlitchLogger.hasEntries())
    }

    @Test
    fun settingsUi_dualMicDiagnostics_andAudioMixerSlider_displayAllControlsAndRanges() {
        val diagText = formatDualMicDiagnosticsText(
            serviceConnected = true,
            enabledInSystem = true,
            ourMicSilenced = false,
            otherAppMicSource = null,
            echoCancellationMode = EchoCancellationMode.STRONG,
            aecStatus = AudioEffectAttachStatus.ATTACHED,
            nsStatus = AudioEffectAttachStatus.NOT_AVAILABLE
        )
        assertTrue(diagText.contains("Echo cancellation: Strong, AEC: attached, NS: not available"))

        composeRule.setContent {
            KuLiveTheme {
                GeneralSettingsScreen(isLoading = false, onNavigate = {})
            }
        }
        composeRule.waitForIdle()

        // Mic source selector removed from Settings UI
        composeRule.onAllNodesWithTag("mic_source_card").assertCountEquals(0)

        // Echo Cancellation is now a clean ON/OFF switch (AUTO on speaker defaults ON)
        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("echo_cancellation_card"))
        composeRule.onNodeWithText("Echo Cancellation").assertIsDisplayed()
        composeRule.onNodeWithText("Enable it if doing live without earphone").assertIsDisplayed()
        composeRule.onNodeWithTag("echo_cancellation_switch").assertIsOn().performClick()
        composeRule.waitForIdle()
        assertEquals(EchoCancellationMode.OFF, StudioPreferences(context).getEchoCancellationModeSync())
        composeRule.onNodeWithTag("echo_cancellation_switch").assertIsOff().performClick()
        composeRule.waitForIdle()
        assertEquals(EchoCancellationMode.STRONG, StudioPreferences(context).getEchoCancellationModeSync())

        // Developer Settings collapsed by default -> moved items are hidden from main list
        composeRule.onAllNodesWithTag("debug_stress_mode_switch_card").assertCountEquals(0)
        composeRule.onAllNodesWithTag("safe_video_mode_switch_card").assertCountEquals(0)
        composeRule.onAllNodesWithTag("audio_glitch_log_switch_card").assertCountEquals(0)
        composeRule.onAllNodesWithTag("show_overlay_in_stream_switch_card").assertCountEquals(0)
        composeRule.onAllNodesWithTag("support_report_card").assertCountEquals(0)
        composeRule.onAllNodesWithTag("backup_export_card").assertCountEquals(0)

        // Expand Developer Settings above About
        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("developer_settings_card"))
        composeRule.onNodeWithText("Developer Settings").assertIsDisplayed()
        composeRule.onNodeWithTag("developer_settings_card").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("debug_stress_mode_switch_card"))
        composeRule.onNodeWithTag("debug_stress_mode_switch_card").assertIsDisplayed()

        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("safe_video_mode_switch_card"))
        composeRule.onNodeWithTag("safe_video_mode_switch_card").assertIsDisplayed()

        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("audio_glitch_log_switch_card"))
        composeRule.onNodeWithText("Audio glitch log").assertIsDisplayed()
        composeRule.onNodeWithText("Records echo, double sound and voice glitches to help find problems.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("audio_glitch_log_switch").performClick()
        composeRule.waitForIdle()
        assertFalse(StudioPreferences(context).isAudioGlitchLogEnabledSync())

        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("show_overlay_in_stream_switch_card"))
        composeRule.onNodeWithTag("show_overlay_in_stream_switch_card").assertIsDisplayed()

        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("support_report_card"))
        composeRule.onNodeWithTag("support_report_card").assertIsDisplayed()

        composeRule.onNodeWithTag("general_settings_list")
            .performScrollToNode(hasTestTag("backup_export_card"))
        composeRule.onNodeWithTag("backup_export_card").assertIsDisplayed()
    }

    @Test
    fun dualMicDiagnosticsUi_showsEchoCancellationAndEffectStatuses() {
        val engine = RtmpStreamEngine.getInstance(context)
        engine.setEchoCancellationMode(EchoCancellationMode.AUTO)

        composeRule.setContent {
            KuLiveTheme {
                Box(
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    DualMicCard()
                }
            }
        }
        composeRule.waitForIdle()
        // No external earphones attached in Robolectric default -> AUTO resolves to Strong
        composeRule.onNodeWithTag("dual_mic_echo_diagnostics_text")
            .assertTextContains("Echo cancellation: Strong", substring = true)
    }

    @Test
    fun audioMixer_shows200PercentMicDisplayAndDspControls() {
        val engine = RtmpStreamEngine.getInstance(context)
        engine.setMicVolume(1.8f)
        val viewModel = StreamViewModel(context)

        composeRule.setContent {
            KuLiveTheme {
                AudioMixerScreen(onBack = {}, viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audio_mixer_mic_percent").assertTextEquals("180%")
        composeRule.onNodeWithTag("audio_mixer_mic_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_mix_mode_card").assertIsDisplayed()
        composeRule.onNodeWithTag("final_mix_meter_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("mic_dsp_card").performScrollTo().assertIsDisplayed()
    }
}
