package com.zerolag.livestudio.capture

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.data.preferences.StudioPreferences
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import com.zerolag.livestudio.util.CrashReportManager
import kotlin.math.roundToInt
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class VideoPlayerManager(
    private val context: Context,
    private val compositor: StudioCanvasCompositor
) {
    data class VideoQualitySelection(
        val width: Int,
        val height: Int,
        val isLowerThanCanvas: Boolean,
        val fallbackReason: String? = null
    )

    companion object {
        private const val TAG = "VideoPlayerManager"
        private const val DEFAULT_TARGET_WIDTH = 1280
        private const val DEFAULT_TARGET_HEIGHT = 720
        private const val MAX_NATIVE_LONG_SIDE = 1920
        private const val SAFE_MODE_LONG_SIDE = 1280
        private const val SAFE_MODE_SHORT_SIDE = 720
        private const val DEFAULT_STREAM_FPS = 30
        private const val INIT_TIMEOUT_MS = 3500L
        private const val LOW_MEMORY_THRESHOLD_BYTES = 192L * 1024L * 1024L
        private const val LOAD_MIN_BUFFER_MS = 1500
        private const val LOAD_MAX_BUFFER_MS = 3000
        private const val LOAD_BUFFER_FOR_PLAYBACK_MS = 250
        private const val LOAD_BUFFER_FOR_REBUFFER_MS = 500
        private const val MIN_LAYER_PIXEL_DIM = 64

        fun capToSafe720pDimensions(width: Int, height: Int): Pair<Int, Int> {
            if (width <= 0 || height <= 0) return DEFAULT_TARGET_WIDTH to DEFAULT_TARGET_HEIGHT
            val maxW = if (width >= height) SAFE_MODE_LONG_SIDE else SAFE_MODE_SHORT_SIDE
            val maxH = if (width >= height) SAFE_MODE_SHORT_SIDE else SAFE_MODE_LONG_SIDE
            val scale = minOf(1f, maxW.toFloat() / width.toFloat(), maxH.toFloat() / height.toFloat())
            val w = ((((width * scale).roundToInt()) + 1) / 2) * 2
            val h = ((((height * scale).roundToInt()) + 1) / 2) * 2
            return w.coerceAtLeast(2) to h.coerceAtLeast(2)
        }

        fun computeNativeTargetDimensions(
            rawWidth: Int,
            rawHeight: Int,
            pixelWidthHeightRatio: Float = 1f,
            unappliedRotationDegrees: Int = 0,
            maxLongSide: Int = MAX_NATIVE_LONG_SIDE
        ): Pair<Int, Int> {
            if (rawWidth <= 0 || rawHeight <= 0) return DEFAULT_TARGET_WIDTH to DEFAULT_TARGET_HEIGHT

            val sar = if (pixelWidthHeightRatio > 0f) pixelWidthHeightRatio else 1f
            var effW = if (sar != 1f) (rawWidth * sar).roundToInt().coerceAtLeast(2) else rawWidth
            var effH = rawHeight.coerceAtLeast(2)

            if (unappliedRotationDegrees == 90 || unappliedRotationDegrees == 270) {
                val tmp = effW
                effW = effH
                effH = tmp
            }

            val longSide = maxOf(effW, effH)
            if (longSide > maxLongSide) {
                val scale = maxLongSide.toFloat() / longSide.toFloat()
                effW = (effW * scale).roundToInt()
                effH = (effH * scale).roundToInt()
            }

            val finalW = (((effW + 1) / 2) * 2).coerceAtLeast(2)
            val finalH = (((effH + 1) / 2) * 2).coerceAtLeast(2)
            return finalW to finalH
        }

        /**
         * Computes optimal decode/FBO output dimensions for a video layer given:
         * - Source raw size, SAR, rotation
         * - Active stream canvas dimensions (supports 1280x720 and 1920x1080+)
         * - Device memory headroom and hardware decoder size limits
         *
         * Preserves source aspect ratio, enforces even dimensions, caps long side at 1920 (or 1280x720 in Safe Video Mode),
         * and NEVER upscales a low-resolution source.
         */
        fun selectOptimalDecodeDimensions(
            rawWidth: Int,
            rawHeight: Int,
            pixelWidthHeightRatio: Float = 1f,
            unappliedRotationDegrees: Int = 0,
            canvasWidth: Int = 1280,
            canvasHeight: Int = 720,
            isLowMemoryDevice: Boolean = false,
            availableMemBytes: Long = Long.MAX_VALUE,
            safeVideoMode: Boolean = false,
            decoderMaxChecker: ((Int, Int) -> Boolean)? = null
        ): VideoQualitySelection {
            if (rawWidth <= 0 || rawHeight <= 0) {
                val fallbackW = canvasWidth.coerceIn(640, MAX_NATIVE_LONG_SIDE)
                val fallbackH = canvasHeight.coerceIn(360, MAX_NATIVE_LONG_SIDE)
                val (safeW, safeH) = if (safeVideoMode) {
                    capToSafe720pDimensions(fallbackW, fallbackH)
                } else {
                    (((fallbackW + 1) / 2) * 2) to (((fallbackH + 1) / 2) * 2)
                }
                return VideoQualitySelection(
                    width = safeW,
                    height = safeH,
                    isLowerThanCanvas = false,
                    fallbackReason = if (safeVideoMode) "Safe Video Mode active (capped at 1280x720)" else null
                )
            }

            val sar = if (pixelWidthHeightRatio > 0f) pixelWidthHeightRatio else 1f
            var effW = if (sar != 1f) (rawWidth * sar).roundToInt().coerceAtLeast(2) else rawWidth
            var effH = rawHeight.coerceAtLeast(2)
            if (unappliedRotationDegrees == 90 || unappliedRotationDegrees == 270) {
                val tmp = effW
                effW = effH
                effH = tmp
            }
            val nativeW = (((effW + 1) / 2) * 2).coerceAtLeast(2)
            val nativeH = (((effH + 1) / 2) * 2).coerceAtLeast(2)
            val nativeLongSide = maxOf(nativeW, nativeH)

            val canvasLongSide = maxOf(canvasWidth, canvasHeight).coerceIn(640, MAX_NATIVE_LONG_SIDE)
            val targetCap = minOf(nativeLongSide, canvasLongSide)

            val memoryCap = when {
                safeVideoMode -> SAFE_MODE_LONG_SIDE
                isLowMemoryDevice || availableMemBytes < LOW_MEMORY_THRESHOLD_BYTES -> 1280
                else -> MAX_NATIVE_LONG_SIDE
            }

            val candidateCap = minOf(targetCap, memoryCap)
            var fallbackReason: String? = null

            if (safeVideoMode) {
                fallbackReason = "Safe Video Mode active (max 1280x720, max 1 video layer)"
            } else if (nativeLongSide < canvasLongSide) {
                fallbackReason = "Source ${nativeW}x${nativeH} is lower than canvas ${canvasWidth}x${canvasHeight}; keeping native resolution without upscaling"
            } else if (memoryCap < targetCap) {
                fallbackReason = "Memory pressure detected (lowMem=$isLowMemoryDevice, availMB=${availableMemBytes / (1024 * 1024)}); capping decode long side to $memoryCap"
            }

            val stepDownTiers = listOf(candidateCap, 1280, 854, 640).distinct().filter { it <= candidateCap }
            var selected = computeNativeTargetDimensions(
                rawWidth = rawWidth,
                rawHeight = rawHeight,
                pixelWidthHeightRatio = pixelWidthHeightRatio,
                unappliedRotationDegrees = unappliedRotationDegrees,
                maxLongSide = candidateCap
            )

            if (decoderMaxChecker != null) {
                var matched = false
                for (tier in stepDownTiers) {
                    val candidate = computeNativeTargetDimensions(
                        rawWidth = rawWidth,
                        rawHeight = rawHeight,
                        pixelWidthHeightRatio = pixelWidthHeightRatio,
                        unappliedRotationDegrees = unappliedRotationDegrees,
                        maxLongSide = tier
                    )
                    if (decoderMaxChecker(candidate.first, candidate.second)) {
                        if (tier < candidateCap && fallbackReason == null) {
                            fallbackReason = "Hardware decoder limit exceeded at ${selected.first}x${selected.second}; stepping down to ${candidate.first}x${candidate.second}"
                        }
                        selected = candidate
                        matched = true
                        break
                    }
                    selected = candidate
                }
                if (!matched && fallbackReason == null) {
                    fallbackReason = "Hardware decoder capability limit reached; falling back to safe ${selected.first}x${selected.second}"
                }
            }

            if (safeVideoMode) {
                selected = capToSafe720pDimensions(selected.first, selected.second)
            }

            val isLower = maxOf(selected.first, selected.second) < canvasLongSide
            return VideoQualitySelection(
                width = selected.first,
                height = selected.second,
                isLowerThanCanvas = isLower,
                fallbackReason = fallbackReason
            )
        }

        fun computeLayerCappedSize(
            decodedW: Int,
            decodedH: Int,
            layerMaxW: Int,
            layerMaxH: Int
        ): Pair<Int, Int> {
            val safeW = (((decodedW + 1) / 2) * 2).coerceAtLeast(MIN_LAYER_PIXEL_DIM)
            val safeH = (((decodedH + 1) / 2) * 2).coerceAtLeast(MIN_LAYER_PIXEL_DIM)
            val boundW = layerMaxW.coerceIn(MIN_LAYER_PIXEL_DIM, MAX_NATIVE_LONG_SIDE)
            val boundH = layerMaxH.coerceIn(MIN_LAYER_PIXEL_DIM, 1080)
            if (safeW <= boundW && safeH <= boundH) return safeW to safeH
            val scale = minOf(boundW.toFloat() / safeW.toFloat(), boundH.toFloat() / safeH.toFloat())
            val outW = ((((safeW * scale).roundToInt()) + 1) / 2) * 2
            val outH = ((((safeH * scale).roundToInt()) + 1) / 2) * 2
            return outW.coerceAtLeast(MIN_LAYER_PIXEL_DIM) to outH.coerceAtLeast(MIN_LAYER_PIXEL_DIM)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val studioPrefs = StudioPreferences(context)
    private val setupExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "VideoSetupWorker").apply { isDaemon = true }
    }

    @Volatile
    private var streamCanvasWidth: Int = DEFAULT_TARGET_WIDTH

    @Volatile
    private var streamCanvasHeight: Int = DEFAULT_TARGET_HEIGHT

    @Volatile
    private var targetStreamFps: Int = DEFAULT_STREAM_FPS

    @Volatile
    private var isGloballyPaused: Boolean = false

    @Volatile
    private var isMemoryPressure720pCap: Boolean = false

    @Volatile
    private var isThermal720pCap: Boolean = false

    private var lastInternalVolume: Float = 1.0f
    private var lastInternalMuted: Boolean = false

    fun isSafeVideoModeEnabled(): Boolean = studioPrefs.isSafeVideoModeSync()

    internal fun isEffective720pCapActive(): Boolean =
        isSafeVideoModeEnabled() || isMemoryPressure720pCap || isThermal720pCap

    fun setMemoryPressure720pCap(enabled: Boolean) {
        if (isMemoryPressure720pCap != enabled) {
            isMemoryPressure720pCap = enabled
            Log.i(TAG, "VideoPlayerManager memory pressure 720p cap -> $enabled")
            resizeActiveHoldersToCanvas()
        }
    }

    fun setThermal720pCap(enabled: Boolean) {
        if (isThermal720pCap != enabled) {
            isThermal720pCap = enabled
            Log.i(TAG, "VideoPlayerManager thermal 720p cap -> $enabled")
            resizeActiveHoldersToCanvas()
        }
    }

    fun updateStreamCanvasDimensions(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            val changed = width != streamCanvasWidth || height != streamCanvasHeight
            streamCanvasWidth = width
            streamCanvasHeight = height
            if (changed) {
                resizeActiveHoldersToCanvas()
            }
        }
    }

    fun updateStreamFps(fps: Int) {
        targetStreamFps = fps.coerceIn(15, 60)
    }

    internal class VideoHolder(
        val sourceId: Long,
        var videoUri: String,
        var player: ExoPlayer? = null,
        var grabber: VideoGlFrameGrabber? = null,
        var targetWidth: Int = DEFAULT_TARGET_WIDTH,
        var targetHeight: Int = DEFAULT_TARGET_HEIGHT,
        var layerMaxWidth: Int = DEFAULT_TARGET_WIDTH,
        var layerMaxHeight: Int = DEFAULT_TARGET_HEIGHT,
        var rawVideoWidth: Int = 0,
        var rawVideoHeight: Int = 0,
        var rawPixelRatio: Float = 1f,
        var rawRotationDegrees: Int = 0,
        var isLooping: Boolean = true,
        var isMuted: Boolean = false,
        var volume: Float = 1.0f,
        var isPlaying: Boolean = true,
        var isVisible: Boolean = true,
        var startPositionMs: Long = 0L,
        @Volatile var isStaged: Boolean = false,
        @Volatile var stagedFirstBitmap: android.graphics.Bitmap? = null,
        @Volatile var stagedReadyCallback: ((Long) -> Unit)? = null,
        @Volatile var isReleased: Boolean = false,
        @Volatile var hasReceivedFrame: Boolean = false,
        @Volatile var hasError: Boolean = false,
        @Volatile var hasPlaybackEnded: Boolean = false,
        @Volatile var pendingRestartFromStart: Boolean = false,
        @Volatile var isPlayerReady: Boolean = false,
        var lastAppliedEffectiveVol: Float = -1f,
        var initTimeoutRunnable: Runnable? = null
    )

    private val activeHolders = ConcurrentHashMap<Long, VideoHolder>()
    private val stagedHolders = ConcurrentHashMap<Long, VideoHolder>()

    fun getAliveHolderCount(): Int = activeHolders.size + stagedHolders.size
    internal fun getActiveHolderCountForTest(): Int = activeHolders.size
    internal fun getStagedHolderCountForTest(): Int = stagedHolders.size

    fun isSourceReady(sourceId: Long): Boolean {
        val holder = activeHolders[sourceId] ?: return false
        return !holder.isReleased && !holder.hasError && holder.hasReceivedFrame
    }

    private fun computeLayerPixelBounds(source: SourceEntity): Pair<Int, Int> {
        val w = (source.width * streamCanvasWidth).roundToInt().coerceIn(MIN_LAYER_PIXEL_DIM, MAX_NATIVE_LONG_SIDE)
        val h = (source.height * streamCanvasHeight).roundToInt().coerceIn(MIN_LAYER_PIXEL_DIM, MAX_NATIVE_LONG_SIDE)
        return (((w + 1) / 2) * 2) to (((h + 1) / 2) * 2)
    }

    private fun resizeActiveHoldersToCanvas() {
        val cap720pNow = isEffective720pCapActive()
        for (holder in activeHolders.values) {
            if (holder.isReleased || holder.hasError) continue
            val w = holder.rawVideoWidth
            val h = holder.rawVideoHeight
            if (w <= 0 || h <= 0) continue
            val quality = selectOptimalDecodeDimensions(
                rawWidth = w,
                rawHeight = h,
                pixelWidthHeightRatio = holder.rawPixelRatio,
                unappliedRotationDegrees = holder.rawRotationDegrees,
                canvasWidth = streamCanvasWidth,
                canvasHeight = streamCanvasHeight,
                safeVideoMode = cap720pNow,
                decoderMaxChecker = ::checkDecoderSupportsSize
            )
            val (cappedW, cappedH) = computeLayerCappedSize(
                quality.width,
                quality.height,
                holder.layerMaxWidth,
                holder.layerMaxHeight
            )
            if (cappedW != holder.targetWidth || cappedH != holder.targetHeight) {
                holder.targetWidth = cappedW
                holder.targetHeight = cappedH
                holder.grabber?.resize(cappedW, cappedH)
            }
        }
    }

    @Synchronized
    fun stageSources(
        sources: List<SourceEntity>,
        canvasWidth: Int = streamCanvasWidth,
        canvasHeight: Int = streamCanvasHeight,
        onLayerReadyOrFailed: (Long) -> Unit
    ): Set<Long> {
        updateStreamCanvasDimensions(canvasWidth, canvasHeight)
        cancelStagedSources()

        val videoSources = sources.filter { it.sourceType == SourceType.VIDEO && it.isVisible }
        val maxConcurrentVideoLayers = if (isSafeVideoModeEnabled()) 1 else 2
        val cappedSources = videoSources.take(maxConcurrentVideoLayers)
        val stagedIds = mutableSetOf<Long>()

        for (source in cappedSources) {
            val json = try { JSONObject(source.configJson) } catch (_: Exception) { JSONObject() }
            val videoUri = json.optString("videoUri", "")
            val loop = json.optBoolean("loop", true)
            val muted = json.optBoolean("muted", false)
            val vol = json.optDouble("volume", 1.0).toFloat().coerceIn(0f, 1f)
            val playing = json.optBoolean("isPlaying", true)
            val startPosMs = json.optLong("startPositionMs", json.optLong("startTimeMs", 0L)).coerceAtLeast(0L)
            val (layerMaxW, layerMaxH) = computeLayerPixelBounds(source)

            val existingActive = activeHolders[source.id]
            if (existingActive != null && !existingActive.isReleased && !existingActive.hasError &&
                existingActive.videoUri == videoUri && videoUri.isNotEmpty()
            ) {
                // Already active in current scene with same URI; ready immediately
                continue
            }

            if (videoUri.isEmpty()) {
                onLayerReadyOrFailed(source.id)
                continue
            }

            stagedIds.add(source.id)
            setupNewPlayer(
                sourceId = source.id,
                videoUri = videoUri,
                loop = loop,
                muted = muted,
                volume = vol,
                isPlaying = playing,
                isVisible = source.isVisible,
                startPositionMs = startPosMs,
                internalVolume = lastInternalVolume,
                isInternalMuted = lastInternalMuted,
                layerMaxWidth = layerMaxW,
                layerMaxHeight = layerMaxH,
                isStaged = true,
                onStagedReadyOrFailed = onLayerReadyOrFailed
            )
        }
        return stagedIds
    }

    @Synchronized
    fun commitStagedSources(
        sources: List<SourceEntity>,
        internalVolume: Float,
        isInternalMuted: Boolean,
        restartFromStart: Boolean = false
    ) {
        lastInternalVolume = internalVolume
        lastInternalMuted = isInternalMuted

        val videoSources = sources.filter { it.sourceType == SourceType.VIDEO }
        val maxConcurrentVideoLayers = if (isSafeVideoModeEnabled()) 1 else 2
        val cappedSources = videoSources.sortedByDescending { it.isVisible }.take(maxConcurrentVideoLayers)
        val cappedIds = cappedSources.map { it.id }.toSet()

        // Release old active holders not present in the new scene
        for (oldId in activeHolders.keys.toList()) {
            if (oldId !in cappedIds) {
                releaseSource(oldId)
            }
        }

        // Promote staged holders for the new scene, release any leftover staged holders
        val toPromote = mutableMapOf<Long, VideoHolder>()
        for ((id, staged) in stagedHolders.entries.toList()) {
            stagedHolders.remove(id)
            if (id in cappedIds && !staged.isReleased) {
                toPromote[id] = staged
            } else {
                releaseHolderResources(staged, clearStatus = false)
            }
        }

        for ((id, holder) in toPromote) {
            val previousActive = activeHolders.put(id, holder)
            if (previousActive != null && previousActive !== holder) {
                releaseHolderResources(previousActive, clearStatus = false)
            }
            holder.isStaged = false
            holder.pendingRestartFromStart = true
            holder.stagedReadyCallback = null
            holder.initTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            val firstBmp = holder.stagedFirstBitmap
            holder.stagedFirstBitmap = null
            if (firstBmp != null && !firstBmp.isRecycled && !holder.hasError) {
                compositor.updateVideoFrame(id, firstBmp)
            } else if (holder.hasError) {
                compositor.setVideoLayerStatus(id, StudioCanvasCompositor.VideoLayerStatus.ERROR)
            } else {
                compositor.clearVideoFrame(id, clearStatus = false)
            }

            mainHandler.post {
                if (holder.isReleased || activeHolders[id] !== holder) return@post
                val player = holder.player ?: return@post
                if (holder.isVisible && holder.isPlaying && !isGloballyPaused && !holder.hasError) {
                    applyRestartOrDeferToReady(holder, player, shouldPlay = true)
                } else {
                    player.playWhenReady = false
                    if (player.isPlaying) player.pause()
                }
            }
        }

        // Now run normal syncSources so promoted & shared holders get updated playback/volume state
        syncSourcesInternal(
            sources = sources,
            internalVolume = internalVolume,
            isInternalMuted = isInternalMuted,
            restartFromStart = restartFromStart,
            skipRestartForIds = toPromote.keys
        )
    }

    @Synchronized
    fun cancelStagedSources() {
        val entries = stagedHolders.entries.toList()
        stagedHolders.clear()
        for ((_, holder) in entries) {
            holder.stagedReadyCallback = null
            holder.stagedFirstBitmap = null
            releaseHolderResources(holder, clearStatus = false)
        }
    }

    @Synchronized
    fun syncSources(
        sources: List<SourceEntity>,
        internalVolume: Float,
        isInternalMuted: Boolean,
        restartFromStart: Boolean = false
    ) {
        syncSourcesInternal(
            sources = sources,
            internalVolume = internalVolume,
            isInternalMuted = isInternalMuted,
            restartFromStart = restartFromStart,
            skipRestartForIds = emptySet()
        )
    }

    @Synchronized
    private fun syncSourcesInternal(
        sources: List<SourceEntity>,
        internalVolume: Float,
        isInternalMuted: Boolean,
        restartFromStart: Boolean,
        skipRestartForIds: Set<Long>
    ) {
        lastInternalVolume = internalVolume
        lastInternalMuted = isInternalMuted

        val videoSources = sources.filter { it.sourceType == SourceType.VIDEO }
        val maxConcurrentVideoLayers = if (isSafeVideoModeEnabled()) 1 else 2
        val cappedSources = videoSources.sortedByDescending { it.isVisible }.take(maxConcurrentVideoLayers)
        val cappedIds = cappedSources.map { it.id }.toSet()

        // Release players for removed or capped-out sources cleanly
        val removedIds = activeHolders.keys.filter { it !in cappedIds }
        for (removedId in removedIds) {
            releaseSource(removedId)
        }

        for (source in cappedSources) {
            val json = try { JSONObject(source.configJson) } catch (_: Exception) { JSONObject() }
            val videoUri = json.optString("videoUri", "")
            val loop = json.optBoolean("loop", true)
            val muted = json.optBoolean("muted", false)
            val vol = json.optDouble("volume", 1.0).toFloat().coerceIn(0f, 1f)
            val playing = json.optBoolean("isPlaying", true)
            val startPosMs = json.optLong("startPositionMs", json.optLong("startTimeMs", 0L)).coerceAtLeast(0L)
            val (layerMaxW, layerMaxH) = computeLayerPixelBounds(source)

            val existing = activeHolders[source.id]
            if (existing != null && !existing.isReleased) {
                val uriChanged = existing.videoUri != videoUri && videoUri.isNotEmpty()
                val loopChanged = existing.isLooping != loop
                val mutedChanged = existing.isMuted != muted
                val playingChanged = existing.isPlaying != playing
                val visibilityChanged = existing.isVisible != source.isVisible
                val startPosChanged = existing.startPositionMs != startPosMs
                val boundsChanged = existing.layerMaxWidth != layerMaxW || existing.layerMaxHeight != layerMaxH
                val effectiveVol = if (muted || isInternalMuted) 0f else (vol * internalVolume).coerceIn(0f, 1f)
                val volChanged = mutedChanged || existing.volume != vol || existing.lastAppliedEffectiveVol != effectiveVol

                if (uriChanged) existing.videoUri = videoUri
                existing.isLooping = loop
                existing.isMuted = muted
                existing.volume = vol
                existing.isPlaying = playing
                existing.isVisible = source.isVisible
                existing.startPositionMs = startPosMs
                existing.layerMaxWidth = layerMaxW
                existing.layerMaxHeight = layerMaxH

                if (boundsChanged && existing.rawVideoWidth > 0 && existing.rawVideoHeight > 0) {
                    val quality = selectOptimalDecodeDimensions(
                        rawWidth = existing.rawVideoWidth,
                        rawHeight = existing.rawVideoHeight,
                        pixelWidthHeightRatio = existing.rawPixelRatio,
                        unappliedRotationDegrees = existing.rawRotationDegrees,
                        canvasWidth = streamCanvasWidth,
                        canvasHeight = streamCanvasHeight,
                        safeVideoMode = isEffective720pCapActive(),
                        decoderMaxChecker = ::checkDecoderSupportsSize
                    )
                    val (cappedW, cappedH) = computeLayerCappedSize(quality.width, quality.height, layerMaxW, layerMaxH)
                    if (cappedW != existing.targetWidth || cappedH != existing.targetHeight) {
                        existing.targetWidth = cappedW
                        existing.targetHeight = cappedH
                        existing.grabber?.resize(cappedW, cappedH)
                    }
                }

                if (!uriChanged && !loopChanged && !playingChanged && !visibilityChanged && !restartFromStart && !startPosChanged && !volChanged && !boundsChanged && !existing.pendingRestartFromStart) {
                    continue
                }

                if (uriChanged) {
                    existing.hasReceivedFrame = false
                    existing.hasError = false
                    existing.hasPlaybackEnded = false
                    existing.isPlayerReady = false
                    existing.pendingRestartFromStart = true
                    compositor.clearVideoFrame(source.id)
                    compositor.setVideoLayerStatus(source.id, StudioCanvasCompositor.VideoLayerStatus.INITIALIZING)
                }

                if (restartFromStart || (visibilityChanged && source.isVisible)) {
                    existing.pendingRestartFromStart = true
                    CrashReportManager.recordBreadcrumb(TAG, "source=${source.id} scene restart")
                }

                existing.lastAppliedEffectiveVol = effectiveVol

                mainHandler.post {
                    if (existing.isReleased || activeHolders[source.id] !== existing) return@post
                    try {
                        val player = existing.player ?: return@post
                        if (uriChanged) {
                            val mediaItem = resolvePlayableMediaItem(videoUri)
                            if (mediaItem == null) {
                                handleSourceLoadError(existing, "Video file missing or unreadable")
                                return@post
                            }
                            existing.isPlayerReady = false
                            existing.pendingRestartFromStart = true
                            player.setMediaItem(mediaItem)
                            player.prepare()
                        }

                        if (loopChanged) {
                            player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                            if (loop && existing.hasPlaybackEnded) {
                                existing.hasPlaybackEnded = false
                            }
                        }

                        if (mutedChanged || boundsChanged) {
                            applyTrackSelectionParameters(player, existing)
                        }

                        if (volChanged) {
                            player.volume = effectiveVol
                        }

                        val shouldPlay = source.isVisible && playing && !isGloballyPaused && !existing.hasError
                        if (shouldPlay) {
                            val alreadyRestartedByPromote = !uriChanged && source.id in skipRestartForIds
                            val shouldRestartNow = !alreadyRestartedByPromote &&
                                (restartFromStart || (visibilityChanged && source.isVisible) || existing.pendingRestartFromStart)
                            if (shouldRestartNow && !uriChanged) {
                                applyRestartOrDeferToReady(existing, player, shouldPlay = true)
                            } else if (!uriChanged && player.playbackState == Player.STATE_READY && !player.isPlaying && (!existing.hasPlaybackEnded || loop)) {
                                player.play()
                            } else {
                                player.playWhenReady = true
                            }
                        } else {
                            player.playWhenReady = false
                            if (player.isPlaying) player.pause()
                        }
                    } catch (e: Throwable) {
                        Log.w(TAG, "Error updating playback state for ${source.id}: ${e.message}")
                        handleSourceLoadError(existing, "Unable to play video")
                    }
                }
            } else {
                if (videoUri.isNotEmpty()) {
                    setupNewPlayer(
                        sourceId = source.id,
                        videoUri = videoUri,
                        loop = loop,
                        muted = muted,
                        volume = vol,
                        isPlaying = playing,
                        isVisible = source.isVisible,
                        startPositionMs = startPosMs,
                        internalVolume = internalVolume,
                        isInternalMuted = isInternalMuted,
                        layerMaxWidth = layerMaxW,
                        layerMaxHeight = layerMaxH,
                        isStaged = false,
                        onStagedReadyOrFailed = null
                    )
                } else {
                    compositor.clearVideoFrame(source.id)
                    compositor.setVideoLayerStatus(source.id, StudioCanvasCompositor.VideoLayerStatus.ERROR)
                }
            }
        }
    }

    internal fun applyRestartOrDeferToReady(holder: VideoHolder, player: Player, shouldPlay: Boolean) {
        if (player.playbackState == Player.STATE_READY) {
            holder.pendingRestartFromStart = false
            holder.hasPlaybackEnded = false
            player.seekTo(holder.startPositionMs)
            if (shouldPlay && !player.isPlaying) {
                player.play()
            }
        } else {
            holder.pendingRestartFromStart = true
            player.playWhenReady = shouldPlay
        }
    }

    private fun resolvePlayableMediaItem(videoUri: String): MediaItem? {
        return try {
            val uri = Uri.parse(videoUri)
            val scheme = uri.scheme
            if (scheme == null || scheme == "file") {
                val path = uri.path ?: videoUri
                val file = File(path)
                if (!file.exists() || !file.canRead() || file.length() <= 0L) {
                    Log.w(TAG, "Video file unreadable or missing: $path")
                    return null
                }
                MediaItem.fromUri(Uri.fromFile(file))
            } else {
                MediaItem.fromUri(uri)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Invalid video URI '$videoUri': ${e.message}")
            null
        }
    }

    private fun checkDecoderSupportsSize(width: Int, height: Int): Boolean {
        return try {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            val avcDecoders = infos.filter {
                !it.isEncoder && it.supportedTypes.any { t ->
                    t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) ||
                        t.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)
                }
            }
            if (avcDecoders.isEmpty()) return true
            avcDecoders.any { info ->
                info.supportedTypes.any { mime ->
                    try {
                        info.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(width, height) == true
                    } catch (_: Exception) {
                        false
                    }
                }
            }
        } catch (_: Exception) {
            true
        }
    }

    private fun probeLocalVideoDimensions(videoUri: String): Triple<Int, Int, Int>? {
        val retriever = MediaMetadataRetriever()
        return try {
            val uri = Uri.parse(videoUri)
            val scheme = uri.scheme
            if (scheme == null || scheme == "file") {
                val path = uri.path ?: videoUri
                val file = File(path)
                if (!file.exists() || !file.canRead() || file.length() <= 0L) return null
                retriever.setDataSource(file.absolutePath)
            } else {
                retriever.setDataSource(context, uri)
            }
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (w > 0 && h > 0) Triple(w, h, rot) else null
        } catch (_: Throwable) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {}
        }
    }

    private fun selectInitialDimensionsForMemoryAndCanvas(
        videoUri: String? = null,
        safeVideoMode: Boolean = false
    ): Pair<VideoQualitySelection, Triple<Int, Int, Int>?> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        val (lowMem, availMem) = if (am != null) {
            try {
                am.getMemoryInfo(memInfo)
                memInfo.lowMemory to memInfo.availMem
            } catch (_: Exception) {
                false to Long.MAX_VALUE
            }
        } else {
            false to Long.MAX_VALUE
        }
        val probed = videoUri?.let { probeLocalVideoDimensions(it) }
        val selection = selectOptimalDecodeDimensions(
            rawWidth = probed?.first ?: streamCanvasWidth,
            rawHeight = probed?.second ?: streamCanvasHeight,
            unappliedRotationDegrees = probed?.third ?: 0,
            canvasWidth = streamCanvasWidth,
            canvasHeight = streamCanvasHeight,
            isLowMemoryDevice = lowMem,
            availableMemBytes = availMem,
            safeVideoMode = safeVideoMode,
            decoderMaxChecker = ::checkDecoderSupportsSize
        )
        return selection to probed
    }

    @OptIn(UnstableApi::class)
    private fun createHardwarePreferredCodecSelector(): MediaCodecSelector {
        return MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val codecs = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder
            )
            codecs.sortedByDescending { info ->
                val isHardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.hardwareAccelerated || !info.softwareOnly
                } else {
                    val lower = info.name.lowercase()
                    !lower.startsWith("omx.google.") && !lower.startsWith("c2.android.")
                }
                if (isHardware) 1 else 0
            }
        }
    }

    private fun applyTrackSelectionParameters(player: ExoPlayer, holder: VideoHolder) {
        try {
            val trackCapW = minOf(holder.layerMaxWidth, MAX_NATIVE_LONG_SIDE).coerceAtLeast(MIN_LAYER_PIXEL_DIM)
            val trackCapH = minOf(holder.layerMaxHeight, MAX_NATIVE_LONG_SIDE).coerceAtLeast(MIN_LAYER_PIXEL_DIM)
            val (capW, capH) = if (isEffective720pCapActive()) {
                capToSafe720pDimensions(trackCapW, trackCapH)
            } else {
                trackCapW to trackCapH
            }
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(capW, capH)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, holder.isMuted)
                .build()
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to apply TrackSelectionParameters for source=${holder.sourceId}: ${t.message}")
        }
    }

    private fun isHolderTracked(holder: VideoHolder): Boolean {
        return if (holder.isStaged) {
            stagedHolders[holder.sourceId] === holder
        } else {
            activeHolders[holder.sourceId] === holder
        }
    }

    @OptIn(UnstableApi::class)
    private fun setupNewPlayer(
        sourceId: Long,
        videoUri: String,
        loop: Boolean,
        muted: Boolean,
        volume: Float,
        isPlaying: Boolean,
        isVisible: Boolean,
        startPositionMs: Long,
        internalVolume: Float,
        isInternalMuted: Boolean,
        layerMaxWidth: Int = streamCanvasWidth,
        layerMaxHeight: Int = streamCanvasHeight,
        isStaged: Boolean = false,
        onStagedReadyOrFailed: ((Long) -> Unit)? = null
    ) {
        val effectiveVol = if (muted || isInternalMuted) 0f else (volume * internalVolume).coerceIn(0f, 1f)
        val holder = VideoHolder(
            sourceId = sourceId,
            videoUri = videoUri,
            layerMaxWidth = layerMaxWidth,
            layerMaxHeight = layerMaxHeight,
            isLooping = loop,
            isMuted = muted,
            volume = volume,
            isPlaying = isPlaying,
            isVisible = isVisible,
            startPositionMs = startPositionMs,
            isStaged = isStaged,
            stagedReadyCallback = onStagedReadyOrFailed,
            pendingRestartFromStart = true,
            lastAppliedEffectiveVol = effectiveVol,
            isReleased = false
        )

        if (isStaged) {
            val previousStaged = stagedHolders.put(sourceId, holder)
            if (previousStaged != null && previousStaged !== holder) {
                releaseHolderResources(previousStaged, clearStatus = false)
            }
        } else {
            val previousHolder = activeHolders.put(sourceId, holder)
            if (previousHolder != null && previousHolder !== holder) {
                releaseHolderResources(previousHolder)
            }
            compositor.setVideoLayerStatus(sourceId, StudioCanvasCompositor.VideoLayerStatus.INITIALIZING)
        }

        // Offload MediaMetadataRetriever probe & codec capability checks to VideoSetupWorker
        setupExecutor.execute {
            if (holder.isReleased || !isHolderTracked(holder)) return@execute

            val cap720p = isEffective720pCapActive()
            val mediaItem = try {
                resolvePlayableMediaItem(videoUri)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed resolving video URI for source $sourceId: ${t.message}")
                null
            }
            if (mediaItem == null) {
                handleSourceLoadError(holder, "Video file unreadable or missing")
                return@execute
            }

            CrashReportManager.recordBreadcrumb(TAG, "source=$sourceId probe start uri=$videoUri cap720p=$cap720p staged=${holder.isStaged}")
            val (initialSelection, probed) = try {
                selectInitialDimensionsForMemoryAndCanvas(videoUri, safeVideoMode = cap720p)
            } catch (t: Throwable) {
                Log.w(TAG, "Probe error for source $sourceId: ${t.message}")
                selectOptimalDecodeDimensions(
                    rawWidth = streamCanvasWidth,
                    rawHeight = streamCanvasHeight,
                    canvasWidth = streamCanvasWidth,
                    canvasHeight = streamCanvasHeight,
                    safeVideoMode = cap720p
                ) to null
            }
            if (probed != null) {
                holder.rawVideoWidth = probed.first
                holder.rawVideoHeight = probed.second
                holder.rawRotationDegrees = probed.third
            }
            val (cappedW, cappedH) = computeLayerCappedSize(
                initialSelection.width,
                initialSelection.height,
                holder.layerMaxWidth,
                holder.layerMaxHeight
            )
            holder.targetWidth = cappedW
            holder.targetHeight = cappedH

            CrashReportManager.recordBreadcrumb(
                TAG,
                "source=$sourceId probe end ${cappedW}x${cappedH} (rawOpt=${initialSelection.width}x${initialSelection.height})"
            )
            if (initialSelection.fallbackReason != null) {
                Log.i(TAG, "Source $sourceId initial quality choice ${cappedW}x${cappedH}: ${initialSelection.fallbackReason}")
            }

            if (holder.isReleased || !isHolderTracked(holder)) return@execute

            // Create ExoPlayer on main thread & wire SurfaceTexture GL grabber surface
            mainHandler.post {
                if (holder.isReleased || !isHolderTracked(holder)) return@post

                try {
                    val renderersFactory = DefaultRenderersFactory(context)
                        .setMediaCodecSelector(createHardwarePreferredCodecSelector())
                        .setEnableDecoderFallback(true)
                    val loadControl = DefaultLoadControl.Builder()
                        .setBufferDurationsMs(
                            LOAD_MIN_BUFFER_MS,
                            LOAD_MAX_BUFFER_MS,
                            LOAD_BUFFER_FOR_PLAYBACK_MS,
                            LOAD_BUFFER_FOR_REBUFFER_MS
                        )
                        .build()
                    val player = ExoPlayer.Builder(context, renderersFactory)
                        .setLoadControl(loadControl)
                        .build()
                    holder.player = player
                    applyTrackSelectionParameters(player, holder)
                    CrashReportManager.recordBreadcrumb(TAG, "source=$sourceId player created")

                    val grabber = VideoGlFrameGrabber(
                        sourceId = sourceId,
                        initialWidth = holder.targetWidth,
                        initialHeight = holder.targetHeight,
                        targetFps = targetStreamFps,
                        onSurfaceReady = { readySurface ->
                            mainHandler.post {
                                if (holder.isReleased || holder.hasError || !isHolderTracked(holder)) return@post
                                try {
                                    holder.player?.setVideoSurface(readySurface)
                                } catch (t: Throwable) {
                                    Log.w(TAG, "Failed attaching GL Surface to player for source $sourceId: ${t.message}")
                                    handleSourceLoadError(holder, "Unable to play video")
                                }
                            }
                        },
                        onFrameBitmapReady = { bitmap, _, _ ->
                            if (holder.isReleased || holder.hasError || !isHolderTracked(holder)) return@VideoGlFrameGrabber
                            if (bitmap.isRecycled) return@VideoGlFrameGrabber
                            if (!holder.hasReceivedFrame) {
                                holder.hasReceivedFrame = true
                                holder.initTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                            }
                            if (holder.isStaged) {
                                holder.stagedFirstBitmap = bitmap
                                val cb = holder.stagedReadyCallback
                                holder.stagedReadyCallback = null
                                cb?.invoke(sourceId)
                            } else {
                                compositor.updateVideoFrame(sourceId, bitmap)
                            }
                        },
                        onError = { reason ->
                            Log.w(TAG, "GL frame grabber error for source $sourceId: $reason")
                            if (!holder.isReleased && isHolderTracked(holder)) {
                                handleSourceLoadError(holder, "Unable to play video")
                            }
                        }
                    )
                    holder.grabber = grabber
                    grabber.start()

                    player.addListener(object : Player.Listener {
                        @Suppress("DEPRECATION")
                        override fun onVideoSizeChanged(videoSize: VideoSize) {
                            if (holder.isReleased || !isHolderTracked(holder)) return
                            if (videoSize.width <= 0 || videoSize.height <= 0) return

                            try {
                                holder.rawVideoWidth = videoSize.width
                                holder.rawVideoHeight = videoSize.height
                                holder.rawPixelRatio = videoSize.pixelWidthHeightRatio
                                holder.rawRotationDegrees = videoSize.unappliedRotationDegrees

                                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                                val memInfo = ActivityManager.MemoryInfo()
                                val (lowMem, availMem) = if (am != null) {
                                    try {
                                        am.getMemoryInfo(memInfo)
                                        memInfo.lowMemory to memInfo.availMem
                                    } catch (_: Exception) {
                                        false to Long.MAX_VALUE
                                    }
                                } else {
                                    false to Long.MAX_VALUE
                                }

                                val cap720pNow = isEffective720pCapActive()
                                val quality = selectOptimalDecodeDimensions(
                                    rawWidth = videoSize.width,
                                    rawHeight = videoSize.height,
                                    pixelWidthHeightRatio = videoSize.pixelWidthHeightRatio,
                                    unappliedRotationDegrees = videoSize.unappliedRotationDegrees,
                                    canvasWidth = streamCanvasWidth,
                                    canvasHeight = streamCanvasHeight,
                                    isLowMemoryDevice = lowMem,
                                    availableMemBytes = availMem,
                                    safeVideoMode = cap720pNow,
                                    decoderMaxChecker = ::checkDecoderSupportsSize
                                )
                                val (layerCappedW, layerCappedH) = computeLayerCappedSize(
                                    quality.width,
                                    quality.height,
                                    holder.layerMaxWidth,
                                    holder.layerMaxHeight
                                )

                                if (layerCappedW != holder.targetWidth || layerCappedH != holder.targetHeight) {
                                    Log.i(
                                        TAG,
                                        "Resizing GL grabber for source $sourceId to ${layerCappedW}x${layerCappedH} (raw=${videoSize.width}x${videoSize.height}, layerMax=${holder.layerMaxWidth}x${holder.layerMaxHeight})"
                                    )
                                    holder.targetWidth = layerCappedW
                                    holder.targetHeight = layerCappedH
                                    holder.grabber?.resize(layerCappedW, layerCappedH)
                                }
                            } catch (t: Throwable) {
                                Log.w(TAG, "Error handling onVideoSizeChanged for $sourceId: ${t.message}")
                                handleSourceLoadError(holder, "Video resize failed")
                            }
                        }

                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (holder.isReleased || !isHolderTracked(holder)) return
                            when (playbackState) {
                                Player.STATE_READY -> {
                                    holder.isPlayerReady = true
                                    try {
                                        if (holder.isStaged) {
                                            if (holder.startPositionMs > 0L) {
                                                player.seekTo(holder.startPositionMs)
                                            }
                                            player.playWhenReady = false
                                            return
                                        }
                                        if (holder.pendingRestartFromStart) {
                                            holder.pendingRestartFromStart = false
                                            holder.hasPlaybackEnded = false
                                            if (holder.startPositionMs > 0L || player.currentPosition > 0L) {
                                                player.seekTo(holder.startPositionMs)
                                            }
                                        }
                                        val shouldPlay = holder.isVisible && holder.isPlaying && !isGloballyPaused && !holder.hasError &&
                                            (!holder.hasPlaybackEnded || holder.isLooping)
                                        if (shouldPlay && !player.isPlaying) {
                                            player.play()
                                        }
                                    } catch (t: Throwable) {
                                        Log.w(TAG, "Error on STATE_READY for source $sourceId: ${t.message}")
                                    }
                                }
                                Player.STATE_ENDED -> {
                                    holder.hasPlaybackEnded = !holder.isLooping
                                }
                                Player.STATE_IDLE -> {
                                    holder.isPlayerReady = false
                                }
                                else -> {}
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            if (holder.isReleased || !isHolderTracked(holder)) return
                            Log.w(TAG, "ExoPlayer error for source $sourceId: ${error.message}")
                            CrashReportManager.recordBreadcrumb(TAG, "source=$sourceId player error: ${error.errorCodeName}")
                            handleSourceLoadError(holder, "Unable to play video")
                        }
                    })

                    val audioAttributes = AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .setUsage(C.USAGE_MEDIA)
                        .build()
                    player.setAudioAttributes(audioAttributes, false)

                    val latestVol = if (holder.isMuted || lastInternalMuted) 0f else (holder.volume * lastInternalVolume).coerceIn(0f, 1f)
                    holder.lastAppliedEffectiveVol = latestVol
                    player.volume = latestVol
                    player.repeatMode = if (holder.isLooping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

                    player.setMediaItem(mediaItem)
                    player.playWhenReady = !holder.isStaged && holder.isVisible && holder.isPlaying && !isGloballyPaused
                    player.prepare()

                    val timeoutRunnable = Runnable {
                        if (holder.isReleased || !isHolderTracked(holder)) return@Runnable
                        if (holder.isStaged) {
                            val cb = holder.stagedReadyCallback
                            holder.stagedReadyCallback = null
                            cb?.invoke(sourceId)
                            return@Runnable
                        }
                        if (!holder.hasReceivedFrame && holder.isVisible && holder.isPlaying && !isGloballyPaused) {
                            Log.w(TAG, "Video source $sourceId timed out waiting for first frame; marking ERROR.")
                            compositor.setVideoLayerStatus(sourceId, StudioCanvasCompositor.VideoLayerStatus.ERROR)
                        }
                    }
                    holder.initTimeoutRunnable = timeoutRunnable
                    mainHandler.postDelayed(timeoutRunnable, INIT_TIMEOUT_MS)
                } catch (e: Throwable) {
                    Log.e(TAG, "Error initializing ExoPlayer/GL pipeline for source $sourceId: ${e.message}")
                    handleSourceLoadError(holder, "Unable to play video")
                }
            }
        }
    }

    private fun handleSourceLoadError(holder: VideoHolder, toastMessage: String) {
        holder.hasError = true
        holder.initTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        val wasStaged = holder.isStaged
        val stagedCb = holder.stagedReadyCallback
        holder.stagedReadyCallback = null
        holder.stagedFirstBitmap = null

        if (wasStaged) {
            stagedHolders.remove(holder.sourceId, holder)
            releaseHolderResources(holder, clearStatus = false)
            stagedCb?.invoke(holder.sourceId)
            return
        }

        compositor.clearVideoFrame(holder.sourceId, clearStatus = false)
        compositor.setVideoLayerStatus(holder.sourceId, StudioCanvasCompositor.VideoLayerStatus.ERROR)
        releaseHolderResources(holder, clearStatus = false)
        activeHolders.remove(holder.sourceId, holder)
        mainHandler.post {
            try {
                android.widget.Toast.makeText(context, toastMessage, android.widget.Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
        }
    }

    fun updateInternalAudio(internalVolume: Float, isInternalMuted: Boolean) {
        lastInternalVolume = internalVolume
        lastInternalMuted = isInternalMuted
        mainHandler.post {
            for (holder in activeHolders.values) {
                if (holder.isReleased) continue
                try {
                    val effectiveVol = if (holder.isMuted || isInternalMuted) 0f else (holder.volume * internalVolume).coerceIn(0f, 1f)
                    holder.lastAppliedEffectiveVol = effectiveVol
                    holder.player?.volume = effectiveVol
                } catch (_: Exception) {}
            }
        }
    }

    fun pauseAll() {
        isGloballyPaused = true
        mainHandler.post {
            for (holder in activeHolders.values) {
                if (holder.isReleased) continue
                try {
                    if (holder.player?.isPlaying == true) {
                        holder.player?.pause()
                    }
                } catch (_: Exception) {}
            }
        }
    }

    fun resumeAll() {
        isGloballyPaused = false
        mainHandler.post {
            for (holder in activeHolders.values) {
                if (holder.isReleased || holder.hasError) continue
                try {
                    if (holder.isVisible && holder.isPlaying && (!holder.hasPlaybackEnded || holder.isLooping)) {
                        holder.player?.play()
                    }
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Strict release order:
     * (a) isReleased = true immediately (player & GL grabber stop accepting frames)
     * (b) On mainHandler: player.clearVideoSurface(), player.stop(), player.release()
     * (c) On GL thread (triggered after player surface cleared): detach listener, release Surface & SurfaceTexture,
     *     delete FBO/textures/program, teardown EGL14, then quitSafely() on VideoGLThread.
     */
    private fun releaseHolderResources(holder: VideoHolder, clearStatus: Boolean = true) {
        CrashReportManager.recordBreadcrumb(TAG, "source=${holder.sourceId} release staged=${holder.isStaged}")
        val wasStaged = holder.isStaged
        holder.isReleased = true
        holder.stagedReadyCallback = null
        holder.stagedFirstBitmap = null
        holder.grabber?.markReleased()
        holder.initTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        if (!wasStaged || clearStatus) {
            compositor.clearVideoFrame(holder.sourceId, clearStatus = clearStatus)
        }
        mainHandler.post {
            try {
                holder.player?.clearVideoSurface()
                holder.player?.stop()
                holder.player?.release()
                holder.player = null
            } catch (e: Throwable) {
                Log.w(TAG, "Error releasing ExoPlayer for ${holder.sourceId}: ${e.message}")
            }
            try {
                holder.grabber?.release()
                holder.grabber = null
            } catch (e: Throwable) {
                Log.w(TAG, "Error releasing GL frame grabber for ${holder.sourceId}: ${e.message}")
            }
            if (!wasStaged || clearStatus) {
                compositor.clearVideoFrame(holder.sourceId, clearStatus = clearStatus)
            }
        }
    }

    fun releaseSource(sourceId: Long) {
        val holder = activeHolders.remove(sourceId) ?: return
        releaseHolderResources(holder)
    }

    fun releaseAll() {
        cancelStagedSources()
        for (id in activeHolders.keys.toList()) {
            releaseSource(id)
        }
        compositor.clearAllVideoFrames()
    }

    fun destroy() {
        releaseAll()
        setupExecutor.shutdownNow()
    }
}
