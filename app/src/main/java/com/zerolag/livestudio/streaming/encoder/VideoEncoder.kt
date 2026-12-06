package com.zerolag.livestudio.streaming.encoder

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.streaming.rtmp.RtmpClient
import com.zerolag.livestudio.util.StreamDiagnosticLogger
import kotlin.math.abs

class VideoEncoder(
    private val width: Int = 1280,
    private val height: Int = 720,
    private val fps: Int = 30,
    private val bitrateKbps: Int = 3500,
    private val rtmpClient: RtmpClient,
    private val bitrateModePref: String = StudioPreferences.VIDEO_BITRATE_MODE_CBR,
    private val elapsedRealtimeNanosProvider: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val nanoTimeProvider: () -> Long = { System.nanoTime() },
    private val bitrateModeSupportChecker: (MediaCodec, Int) -> Boolean? = { codec, mode ->
        try {
            codec.codecInfo
                .getCapabilitiesForType(MIME_TYPE)
                ?.encoderCapabilities
                ?.isBitrateModeSupported(mode)
        } catch (_: Exception) {
            null
        }
    }
) {
    companion object {
        private const val TAG = "VideoEncoder"
        private const val MIME_TYPE = MediaFormat.MIMETYPE_VIDEO_AVC
        const val I_FRAME_INTERVAL = 2
        private const val CLOCK_DOMAIN_WINDOW_MS = 500L
        private const val MAX_AHEAD_DRIFT_MS = 40L

        internal fun resolveBitrateMode(
            requestedModePref: String,
            isModeSupported: (Int) -> Boolean?
        ): Pair<Int, Boolean> {
            val wantsVbr = requestedModePref.equals(StudioPreferences.VIDEO_BITRATE_MODE_VBR, ignoreCase = true)
            if (wantsVbr) {
                return MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR to false
            }
            val cbrSupported = isModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            return if (cbrSupported == false) {
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR to true
            } else {
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR to false
            }
        }
    }

    private var mediaCodec: MediaCodec? = null
    private var isEncoderRunning = false
    private var drainThread: Thread? = null

    var inputSurface: Surface? = null
        private set

    private var sps: ByteArray? = null
    private var pps: ByteArray? = null

    private var currentBitrateKbps = bitrateKbps
    internal val bitrateHistoryForTest = mutableListOf<Int>()
    internal val keyframeRequestCountForTest = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile var appliedBitrateMode: Int = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
        private set

    @Volatile private var streamStartTimeNanos = 0L
    @Volatile private var bootMinusMonoNanos = 0L
    @Volatile private var isPublishActive = false
    @Volatile private var lastEncodedFrameElapsedMs = 0L

    fun getLastEncodedFrameElapsedMs(): Long = lastEncodedFrameElapsedMs
    fun getLastVideoPtsMs(): Long = lastVideoPtsMs
    fun getCurrentBitrateKbps(): Int = currentBitrateKbps
    fun getBaseBitrateKbps(): Int = bitrateKbps
    fun getWidth(): Int = width
    fun getHeight(): Int = height
    fun getFps(): Int = fps
    fun getSavedSps(): ByteArray? = sps
    fun getSavedPps(): ByteArray? = pps

    internal fun markEncodedFrameForTest(nowMs: Long = elapsedRealtimeNanosProvider() / 1_000_000L) {
        lastEncodedFrameElapsedMs = nowMs
    }

    fun setStreamStartTime(startTimeNanos: Long, initialLastPtsMs: Long = -1L) {
        streamStartTimeNanos = startTimeNanos
        bootMinusMonoNanos = elapsedRealtimeNanosProvider() - nanoTimeProvider()
        lastVideoPtsMs = initialLastPtsMs
        if (lastEncodedFrameElapsedMs <= 0L) {
            lastEncodedFrameElapsedMs = elapsedRealtimeNanosProvider() / 1_000_000L
        }
        isPublishActive = true
        Log.i(TAG, "VideoEncoder shared stream start clock set (startNs=$startTimeNanos, initialLastPtsMs=$initialLastPtsMs).")
    }

    fun start(): Boolean {
        lastVideoPtsMs = -1L
        streamStartTimeNanos = 0L
        isPublishActive = false
        lastEncodedFrameElapsedMs = elapsedRealtimeNanosProvider() / 1_000_000L
        currentBitrateKbps = bitrateKbps
        Log.i(TAG, "Initializing VideoEncoder Surface-input: ${width}x${height} @ ${fps}fps, ${bitrateKbps}Kbps, mode=$bitrateModePref")
        return try {
            var codec = MediaCodec.createEncoderByType(MIME_TYPE)
            val (resolvedMode, fellBackToVbr) = resolveBitrateMode(bitrateModePref) { mode ->
                bitrateModeSupportChecker(codec, mode)
            }
            appliedBitrateMode = resolvedMode
            if (fellBackToVbr) {
                Log.w(TAG, "BITRATE_MODE_CBR unsupported by AVC encoder; falling back to BITRATE_MODE_VBR")
                StreamDiagnosticLogger.logEvent(
                    "ENCODER_BITRATE_MODE",
                    "requested=CBR unsupported=true fallback=VBR"
                )
            } else {
                val modeName = if (resolvedMode == MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) "VBR" else "CBR"
                Log.i(TAG, "VideoEncoder bitrate mode: $modeName (iFrameInterval=${I_FRAME_INTERVAL}s)")
            }

            val format = MediaFormat.createVideoFormat(MIME_TYPE, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateKbps * 1000)
                setInteger(MediaFormat.KEY_BITRATE_MODE, resolvedMode)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LATENCY, 1)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                }
            }

            // Attempt AVC Profile High, fallback to Main/Baseline if unsupported
            try {
                format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            } catch (e: Exception) {
                Log.w(TAG, "AVCProfileHigh not supported, defaulting to codec standard profile")
            }

            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e: Exception) {
                Log.w(TAG, "High profile configuration failed, falling back to main profile", e)
                try {
                    codec.reset()
                } catch (resetEx: Exception) {
                    try { codec.release() } catch (_: Exception) {}
                    codec = MediaCodec.createEncoderByType(MIME_TYPE)
                }
                format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileMain)
                try {
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                } catch (vbrCheckEx: Exception) {
                    if (resolvedMode == MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) {
                        Log.w(TAG, "CBR configure failed, retrying with VBR fallback", vbrCheckEx)
                        StreamDiagnosticLogger.logEvent(
                            "ENCODER_BITRATE_MODE",
                            "requested=CBR configureFailed=true fallback=VBR"
                        )
                        try { codec.reset() } catch (_: Exception) {}
                        appliedBitrateMode = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                        format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    } else {
                        throw vbrCheckEx
                    }
                }
            }

            inputSurface = codec.createInputSurface()
            codec.start()

            mediaCodec = codec
            isEncoderRunning = true
            startDrainThread()
            true
        } catch (e: Exception) {
            Log.e(TAG, "VideoEncoder start failed: ${e.message}", e)
            false
        }
    }

    fun setVideoBitrate(newBitrateKbps: Int) {
        if (newBitrateKbps <= 0 || newBitrateKbps == currentBitrateKbps) return
        currentBitrateKbps = newBitrateKbps
        bitrateHistoryForTest.add(newBitrateKbps)
        val codec = mediaCodec ?: return
        try {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, newBitrateKbps * 1000)
            }
            codec.setParameters(params)
            Log.i(TAG, "Dynamic ABR: Updated VideoEncoder bitrate to $newBitrateKbps Kbps")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to set video bitrate: ${e.message}")
        }
    }

    private var lastVideoPtsMs = -1L
    private var encodedFrameCount = 0
    private var encodedWindowStartMs = elapsedRealtimeNanosProvider() / 1_000_000L
    private var currentEncodedFps = 0

    /**
     * Maps encoder [presentationTimeUs] onto the shared [streamStartTimeNanos] monotonic clock.
     * Ensures video PTS stays strictly monotonic with zero backward steps or jumps across
     * pause/resume and scene switches.
     */
    internal fun computeNextVideoPtsMs(
        presentationTimeUs: Long,
        nowElapsedNs: Long = elapsedRealtimeNanosProvider(),
        nowMonoNs: Long = nanoTimeProvider()
    ): Long {
        val startNs = if (streamStartTimeNanos > 0L) {
            streamStartTimeNanos
        } else {
            nowElapsedNs.also {
                streamStartTimeNanos = it
                bootMinusMonoNanos = it - nowMonoNs
            }
        }

        val wallElapsedMs = ((nowElapsedNs - startNs) / 1_000_000L).coerceAtLeast(0L)
        val currentBootMinusMonoNs = nowElapsedNs - nowMonoNs
        val effectiveBootMinusMonoNs = if (currentBootMinusMonoNs != 0L) currentBootMinusMonoNs else bootMinusMonoNanos

        val monoDomainPtsMs = ((presentationTimeUs * 1000L + effectiveBootMinusMonoNs) - startNs) / 1_000_000L
        val bootDomainPtsMs = (presentationTimeUs * 1000L - startNs) / 1_000_000L

        var candidatePtsMs = when {
            abs(wallElapsedMs - monoDomainPtsMs) <= CLOCK_DOMAIN_WINDOW_MS -> monoDomainPtsMs
            abs(wallElapsedMs - bootDomainPtsMs) <= CLOCK_DOMAIN_WINDOW_MS -> bootDomainPtsMs
            else -> wallElapsedMs
        }

        if (candidatePtsMs > wallElapsedMs + MAX_AHEAD_DRIFT_MS) {
            candidatePtsMs = wallElapsedMs
        } else if (candidatePtsMs < 0L) {
            candidatePtsMs = 0L
        }

        if (lastVideoPtsMs >= 0L && candidatePtsMs <= lastVideoPtsMs) {
            if (candidatePtsMs < lastVideoPtsMs) {
                Log.w(TAG, "Video PTS backward step prevented (raw=${candidatePtsMs}ms < last=${lastVideoPtsMs}ms)")
            }
            candidatePtsMs = lastVideoPtsMs + 1L
        }

        lastVideoPtsMs = candidatePtsMs
        return candidatePtsMs
    }

    private fun startDrainThread() {
        drainThread = Thread {
            val bufferInfo = MediaCodec.BufferInfo()

            while (isEncoderRunning) {
                val codec = mediaCodec ?: break
                val outputBufferIndex = try {
                    codec.dequeueOutputBuffer(bufferInfo, 10000)
                } catch (e: Exception) {
                    break
                }

                if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val newFormat = codec.outputFormat
                    val csd0 = newFormat.getByteBuffer("csd-0")
                    val csd1 = newFormat.getByteBuffer("csd-1")
                    if (csd0 != null && csd1 != null) {
                        sps = ByteArray(csd0.remaining()).also { csd0.get(it) }
                        pps = ByteArray(csd1.remaining()).also { csd1.get(it) }
                        rtmpClient.sendAvcHeader(sps!!, pps!!)
                    }
                } else if (outputBufferIndex >= 0) {
                    val outputBuffer = codec.getOutputBuffer(outputBufferIndex)
                    if (outputBuffer != null && bufferInfo.size > 0) {
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.limit(bufferInfo.offset + bufferInfo.size)

                            val naluData = ByteArray(bufferInfo.size)
                            outputBuffer.get(naluData)

                            val isKeyframe = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            val nowNs = elapsedRealtimeNanosProvider()
                            val ptsMs = computeNextVideoPtsMs(bufferInfo.presentationTimeUs, nowNs)

                            encodedFrameCount++
                            val nowMs = nowNs / 1_000_000L
                            lastEncodedFrameElapsedMs = nowMs
                            if (nowMs - encodedWindowStartMs >= 1000) {
                                currentEncodedFps = encodedFrameCount
                                encodedFrameCount = 0
                                encodedWindowStartMs = nowMs
                            }

                            rtmpClient.recordEncodedFrame(isKeyframe, currentEncodedFps)
                            rtmpClient.sendVideoData(naluData, ptsMs, isKeyframe)
                        }
                    }
                    codec.releaseOutputBuffer(outputBufferIndex, false)
                }
            }
        }.apply {
            name = "VideoEncoderDrainThread"
            start()
        }
    }

    fun requestKeyFrame() {
        keyframeRequestCountForTest.incrementAndGet()
        try {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            mediaCodec?.setParameters(params)
            Log.i(TAG, "Requested keyframe via PARAMETER_KEY_REQUEST_SYNC_FRAME")
        } catch (e: Exception) {
            Log.w(TAG, "Request keyframe failed: ${e.message}")
        }
    }

    fun stop() {
        isEncoderRunning = false
        try {
            drainThread?.join(1000)
            mediaCodec?.stop()
            mediaCodec?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping VideoEncoder: ${e.message}")
        }
        try {
            inputSurface?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing inputSurface: ${e.message}")
        }
        inputSurface = null
        mediaCodec = null
    }
}
