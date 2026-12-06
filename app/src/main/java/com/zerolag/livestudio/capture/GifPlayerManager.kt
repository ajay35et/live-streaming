package com.zerolag.livestudio.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.bumptech.glide.gifdecoder.GifDecoder
import com.bumptech.glide.gifdecoder.GifHeaderParser
import com.bumptech.glide.gifdecoder.StandardGifDecoder
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages frame decoding and animation playback for GIF layers in the live studio.
 * Uses Glide's StandardGifDecoder for robust, lightweight, hardware-independent animated GIF decoding.
 * Decodes frames on a dedicated background thread according to each frame's delay in milliseconds.
 * Feeds reusable bitmaps to StudioCanvasCompositor and downsizes large GIFs (max 720p) to preserve memory.
 */
class GifPlayerManager(
    private val context: Context,
    private val compositor: StudioCanvasCompositor
) {
    companion object {
        private const val TAG = "GifPlayerManager"
        private const val MAX_WIDTH = 1280
        private const val MAX_HEIGHT = 720
        private const val MAX_LONG_SIDE = 1280
        private const val MAX_SHORT_SIDE = 720
        private const val MAX_BITMAP_POOL_SIZE = 4
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var decodeThread: HandlerThread? = null
    private var decodeHandler: Handler? = null

    init {
        val thread = HandlerThread("GifDecoderThread")
        thread.start()
        decodeThread = thread
        decodeHandler = Handler(thread.looper)
    }

    private class DoubleBufferedOutput {
        private var bufferA: Bitmap? = null
        private var bufferB: Bitmap? = null
        private var canvasA: Canvas? = null
        private var canvasB: Canvas? = null
        private var useA = true
        private val dstRect = android.graphics.Rect()
        private val scalePaint = android.graphics.Paint(
            android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG
        )

        @Synchronized
        fun copyFrame(src: Bitmap, maxTargetW: Int = MAX_WIDTH, maxTargetH: Int = MAX_HEIGHT): Bitmap? {
            if (src.isRecycled || src.width <= 0 || src.height <= 0) return null
            val limitW = if (maxTargetH > maxTargetW || src.height > src.width) MAX_SHORT_SIDE else MAX_LONG_SIDE
            val limitH = if (maxTargetH > maxTargetW || src.height > src.width) MAX_LONG_SIDE else MAX_SHORT_SIDE
            val capW = maxTargetW.coerceIn(64, maxOf(limitW, maxTargetW))
            val capH = maxTargetH.coerceIn(64, maxOf(limitH, maxTargetH))
            val (w, h) = if (src.width > capW || src.height > capH) {
                val scale = minOf(capW.toFloat() / src.width.toFloat(), capH.toFloat() / src.height.toFloat())
                ((src.width * scale).toInt()).coerceAtLeast(1) to ((src.height * scale).toInt()).coerceAtLeast(1)
            } else {
                src.width to src.height
            }

            val target: Bitmap
            val targetCanvas: Canvas
            if (useA) {
                var a = bufferA
                if (a == null || a.isRecycled || a.width != w || a.height != h) {
                    a?.recycle()
                    a = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bufferA = a
                    canvasA = Canvas(a)
                }
                target = a
                targetCanvas = canvasA ?: Canvas(a).also { canvasA = it }
            } else {
                var b = bufferB
                if (b == null || b.isRecycled || b.width != w || b.height != h) {
                    b?.recycle()
                    b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bufferB = b
                    canvasB = Canvas(b)
                }
                target = b
                targetCanvas = canvasB ?: Canvas(b).also { canvasB = it }
            }
            target.eraseColor(android.graphics.Color.TRANSPARENT)
            if (w == src.width && h == src.height) {
                targetCanvas.drawBitmap(src, 0f, 0f, null)
            } else {
                dstRect.set(0, 0, w, h)
                targetCanvas.drawBitmap(src, null, dstRect, scalePaint)
            }
            useA = !useA
            return target
        }

        @Synchronized
        fun recycle() {
            bufferA?.recycle()
            bufferA = null
            canvasA = null
            bufferB?.recycle()
            bufferB = null
            canvasB = null
        }
    }

    private class GifHolder(
        val sourceId: Long,
        var gifUri: String,
        var decoder: StandardGifDecoder?,
        var isPlaying: Boolean = true,
        var desiredPlaying: Boolean = true,
        var targetMaxWidth: Int = MAX_WIDTH,
        var targetMaxHeight: Int = MAX_HEIGHT,
        @Volatile var isStaged: Boolean = false,
        @Volatile var stagedFirstBitmap: Bitmap? = null,
        @Volatile var numFrames: Int = 1,
        @Volatile var isReleased: Boolean = false,
        var frameRunnable: Runnable? = null,
        val outputBuffers: DoubleBufferedOutput = DoubleBufferedOutput()
    )

    private class PauseScreenHolder(
        val mediaPath: String,
        var decoder: StandardGifDecoder? = null,
        @Volatile var isGif: Boolean = false,
        @Volatile var isPlaying: Boolean = false,
        @Volatile var isReleased: Boolean = false,
        var frameRunnable: Runnable? = null,
        val outputBuffers: DoubleBufferedOutput = DoubleBufferedOutput()
    )

    private val holders = ConcurrentHashMap<Long, GifHolder>()
    private val stagedHolders = ConcurrentHashMap<Long, GifHolder>()
    @Volatile
    private var pauseScreenHolder: PauseScreenHolder? = null
    @Volatile
    private var isGloballyPaused: Boolean = false
    @Volatile
    private var streamCanvasWidth: Int = MAX_WIDTH
    @Volatile
    private var streamCanvasHeight: Int = MAX_HEIGHT

    fun getAliveHolderCount(): Int = holders.size + stagedHolders.size
    internal fun getActiveHolderCountForTest(): Int = holders.size
    internal fun getStagedHolderCountForTest(): Int = stagedHolders.size

    fun updateStreamCanvasDimensions(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            streamCanvasWidth = width
            streamCanvasHeight = height
        }
    }

    private fun computeLayerTargetBounds(source: SourceEntity): Pair<Int, Int> {
        val rawW = (source.width * streamCanvasWidth).toInt().coerceAtLeast(64)
        val rawH = (source.height * streamCanvasHeight).toInt().coerceAtLeast(64)
        val isPortraitCanvas = streamCanvasHeight > streamCanvasWidth
        val limitW = if (isPortraitCanvas) MAX_SHORT_SIDE else MAX_LONG_SIDE
        val limitH = if (isPortraitCanvas) MAX_LONG_SIDE else MAX_SHORT_SIDE
        return minOf(rawW, limitW) to minOf(rawH, limitH)
    }

    private val poolLock = Any()
    private val bitmapPool = ArrayDeque<Bitmap>(MAX_BITMAP_POOL_SIZE)

    private val bitmapProvider = object : GifDecoder.BitmapProvider {
        override fun obtain(width: Int, height: Int, config: Bitmap.Config): Bitmap {
            val safeConfig = config
            val reused = synchronized(poolLock) {
                val iter = bitmapPool.iterator()
                var match: Bitmap? = null
                while (iter.hasNext()) {
                    val candidate = iter.next()
                    if (!candidate.isRecycled &&
                        candidate.isMutable &&
                        candidate.width == width &&
                        candidate.height == height &&
                        candidate.config == safeConfig
                    ) {
                        iter.remove()
                        match = candidate
                        break
                    }
                }
                match
            }
            return if (reused != null) {
                reused.eraseColor(android.graphics.Color.TRANSPARENT)
                reused
            } else {
                Bitmap.createBitmap(width, height, safeConfig)
            }
        }

        override fun release(bitmap: Bitmap) {
            if (bitmap.isRecycled || !bitmap.isMutable) return
            synchronized(poolLock) {
                if (bitmapPool.size < MAX_BITMAP_POOL_SIZE) {
                    bitmapPool.addLast(bitmap)
                } else {
                    bitmap.recycle()
                }
            }
        }

        override fun obtainByteArray(size: Int): ByteArray {
            return ByteArray(size)
        }

        override fun release(bytes: ByteArray) {
            // GC handles ByteArrays
        }

        override fun obtainIntArray(size: Int): IntArray {
            return IntArray(size)
        }

        override fun release(array: IntArray) {
            // GC handles IntArrays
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

        val gifSources = sources.filter { it.sourceType == SourceType.GIF && it.isVisible }
        val stagedIds = mutableSetOf<Long>()

        for (source in gifSources) {
            val uriStr = parseGifUri(source.configJson)
            if (uriStr.isNullOrEmpty()) {
                compositor.setGifLayerStatus(source.id, StudioCanvasCompositor.GifLayerStatus.ERROR)
                onLayerReadyOrFailed(source.id)
                continue
            }
            val existing = holders[source.id]
            if (existing != null && !existing.isReleased && existing.gifUri == uriStr) {
                onLayerReadyOrFailed(source.id)
                continue
            }

            stagedIds.add(source.id)
            val (targetMaxW, targetMaxH) = computeLayerTargetBounds(source)
            val desiredPlaying = parseIsPlaying(source.configJson)
            val holder = GifHolder(
                sourceId = source.id,
                gifUri = uriStr,
                decoder = null,
                isPlaying = false,
                desiredPlaying = desiredPlaying,
                targetMaxWidth = targetMaxW,
                targetMaxHeight = targetMaxH,
                isStaged = true,
                isReleased = false
            )
            stagedHolders[source.id] = holder
            initGifHolderOnDecodeThread(holder, uriStr, onStagedReady = onLayerReadyOrFailed)
        }
        return stagedIds
    }

    @Synchronized
    fun commitStagedSources(
        sources: List<SourceEntity>,
        globallyPaused: Boolean = false,
        restartFromStart: Boolean = true
    ) {
        isGloballyPaused = globallyPaused
        val gifSources = sources.filter { it.sourceType == SourceType.GIF && it.isVisible }
        val activeIds = gifSources.map { it.id }.toSet()

        for (id in holders.keys.toList()) {
            if (!activeIds.contains(id)) {
                releaseSource(id)
            }
        }

        for (staged in stagedHolders.values.toList()) {
            if (staged.sourceId !in activeIds || staged.isReleased) {
                stagedHolders.remove(staged.sourceId, staged)
                releaseStagedHolder(staged)
            }
        }

        val promotedIds = mutableSetOf<Long>()
        for (source in gifSources) {
            val promoted = stagedHolders.remove(source.id)
            if (promoted != null && !promoted.isReleased) {
                promotedIds.add(source.id)
                val prev = holders.put(source.id, promoted)
                if (prev != null && prev !== promoted) {
                    releaseGifHolderInternal(prev)
                }
                promoted.isStaged = false
                promoted.desiredPlaying = parseIsPlaying(source.configJson)
                promoted.isPlaying = promoted.desiredPlaying && !globallyPaused

                val firstBmp = promoted.stagedFirstBitmap
                promoted.stagedFirstBitmap = null
                if (firstBmp != null && !firstBmp.isRecycled) {
                    compositor.updateGifFrame(source.id, firstBmp)
                }

                if (promoted.isPlaying && promoted.numFrames > 1) {
                    decodeHandler?.post {
                        if (promoted.isReleased || holders[source.id] !== promoted) return@post
                        synchronized(promoted) {
                            try { promoted.decoder?.resetFrameIndex() } catch (_: Throwable) {}
                        }
                        if (promoted.isPlaying) {
                            scheduleNextFrame(promoted)
                        }
                    }
                }
            }
        }

        syncSourcesInternal(sources, restartFromStart = restartFromStart, skipIds = promotedIds)
        if (globallyPaused) {
            pauseAll()
        }
    }

    @Synchronized
    fun cancelStagedSources() {
        val remaining = stagedHolders.values.toList()
        stagedHolders.clear()
        for (holder in remaining) {
            releaseStagedHolder(holder)
        }
    }

    private fun releaseStagedHolder(holder: GifHolder) {
        holder.isReleased = true
        holder.isPlaying = false
        holder.stagedFirstBitmap = null
        holder.frameRunnable?.let { decodeHandler?.removeCallbacks(it) }
        holder.frameRunnable = null
        decodeHandler?.post {
            synchronized(holder) {
                try {
                    holder.decoder?.clear()
                    holder.decoder = null
                } catch (_: Throwable) {}
            }
            holder.outputBuffers.recycle()
        }
    }

    /**
     * Synchronize GIF players with the active scene sources.
     * Retains active GIF layers, spins up new ones, and releases removed ones.
     */
    @Synchronized
    fun syncSources(sources: List<SourceEntity>, restartFromStart: Boolean = false) {
        syncSourcesInternal(sources, restartFromStart = restartFromStart, skipIds = emptySet())
    }

    @Synchronized
    private fun syncSourcesInternal(
        sources: List<SourceEntity>,
        restartFromStart: Boolean,
        skipIds: Set<Long>
    ) {
        val gifSources = sources.filter { it.sourceType == SourceType.GIF && it.isVisible }
        val activeIds = gifSources.map { it.id }.toSet()

        // Release removed sources
        for (id in holders.keys.toList()) {
            if (!activeIds.contains(id)) {
                releaseSource(id)
            }
        }

        // Setup or update current sources
        for (source in gifSources) {
            if (source.id in skipIds) continue
            val uriStr = parseGifUri(source.configJson)
            val existing = holders[source.id]
            if (uriStr.isNullOrEmpty()) {
                if (existing != null) releaseSource(source.id)
                compositor.clearGifFrame(source.id, clearStatus = false)
                compositor.setGifLayerStatus(source.id, StudioCanvasCompositor.GifLayerStatus.ERROR)
                continue
            }
            if (existing == null || existing.isReleased) {
                setupNewGif(source)
            } else if (existing.gifUri != uriStr) {
                releaseSource(source.id)
                setupNewGif(source)
            } else {
                val (targetMaxW, targetMaxH) = computeLayerTargetBounds(source)
                existing.targetMaxWidth = targetMaxW
                existing.targetMaxHeight = targetMaxH
                updatePlaybackState(existing, source, restartFromStart)
            }
        }
    }

    private fun setupNewGif(source: SourceEntity) {
        val uriStr = parseGifUri(source.configJson)
        if (uriStr.isNullOrEmpty()) {
            compositor.clearGifFrame(source.id, clearStatus = false)
            compositor.setGifLayerStatus(source.id, StudioCanvasCompositor.GifLayerStatus.ERROR)
            return
        }
        val desiredPlaying = parseIsPlaying(source.configJson)
        val isPlaying = desiredPlaying && !isGloballyPaused
        val (targetMaxW, targetMaxH) = computeLayerTargetBounds(source)

        val holder = GifHolder(
            sourceId = source.id,
            gifUri = uriStr,
            decoder = null,
            isPlaying = isPlaying,
            desiredPlaying = desiredPlaying,
            targetMaxWidth = targetMaxW,
            targetMaxHeight = targetMaxH,
            isStaged = false,
            isReleased = false
        )
        val previous = holders.put(source.id, holder)
        if (previous != null && previous !== holder) {
            releaseGifHolderInternal(previous)
        }
        compositor.setGifLayerStatus(source.id, StudioCanvasCompositor.GifLayerStatus.INITIALIZING)
        initGifHolderOnDecodeThread(holder, uriStr, onStagedReady = null)
    }

    private fun initGifHolderOnDecodeThread(
        holder: GifHolder,
        uriStr: String,
        onStagedReady: ((Long) -> Unit)?
    ) {
        val sourceId = holder.sourceId
        decodeHandler?.post {
            val stillTracked = if (holder.isStaged) stagedHolders[sourceId] === holder else holders[sourceId] === holder
            if (holder.isReleased || !stillTracked) {
                onStagedReady?.invoke(sourceId)
                return@post
            }
            try {
                val bytes = loadGifBytes(uriStr)
                val stillValidAfterLoad = if (holder.isStaged) stagedHolders[sourceId] === holder else holders[sourceId] === holder
                if (holder.isReleased || !stillValidAfterLoad) {
                    onStagedReady?.invoke(sourceId)
                    return@post
                }
                if (bytes == null || bytes.isEmpty()) {
                    Log.e(TAG, "Empty or invalid GIF file at $uriStr")
                    holder.isReleased = true
                    if (holder.isStaged) stagedHolders.remove(sourceId, holder) else holders.remove(sourceId, holder)
                    compositor.setGifLayerStatus(sourceId, StudioCanvasCompositor.GifLayerStatus.ERROR)
                    onStagedReady?.invoke(sourceId)
                    return@post
                }

                val parser = GifHeaderParser()
                parser.setData(bytes)
                val header = parser.parseHeader()

                if (holder.isReleased) {
                    onStagedReady?.invoke(sourceId)
                    return@post
                }
                if (header.numFrames <= 0) {
                    Log.e(TAG, "No frames found in GIF header: $uriStr")
                    holder.isReleased = true
                    if (holder.isStaged) stagedHolders.remove(sourceId, holder) else holders.remove(sourceId, holder)
                    compositor.setGifLayerStatus(sourceId, StudioCanvasCompositor.GifLayerStatus.ERROR)
                    onStagedReady?.invoke(sourceId)
                    return@post
                }

                // Downsample large GIFs to stay within layer bounds and max 1280x720
                val maxW = holder.targetMaxWidth.coerceIn(64, MAX_WIDTH)
                val maxH = holder.targetMaxHeight.coerceIn(64, MAX_HEIGHT)
                var sampleSize = 1
                while (header.width / sampleSize > maxW || header.height / sampleSize > maxH) {
                    sampleSize *= 2
                }

                val decoder = StandardGifDecoder(bitmapProvider)
                decoder.setData(header, java.nio.ByteBuffer.wrap(bytes), sampleSize)
                decoder.advance()

                synchronized(holder) {
                    val trackedNow = if (holder.isStaged) stagedHolders[sourceId] === holder else holders[sourceId] === holder
                    if (holder.isReleased || !trackedNow) {
                        try { decoder.clear() } catch (_: Throwable) {}
                        onStagedReady?.invoke(sourceId)
                        return@post
                    }
                    holder.decoder = decoder
                    holder.numFrames = header.numFrames
                }

                val firstFrame = decoder.nextFrame
                if (firstFrame != null && !firstFrame.isRecycled && !holder.isReleased) {
                    holder.outputBuffers.copyFrame(firstFrame, maxW, maxH)?.let { buffered ->
                        if (holder.isStaged) {
                            holder.stagedFirstBitmap = buffered
                        } else {
                            compositor.updateGifFrame(sourceId, buffered)
                        }
                    }
                }

                if (holder.isStaged) {
                    onStagedReady?.invoke(sourceId)
                } else if (!holder.isReleased && holder.isPlaying && header.numFrames > 1) {
                    scheduleNextFrame(holder)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to initialize GIF decoder for source $sourceId: ${e.message}", e)
                holder.isReleased = true
                if (holder.isStaged) stagedHolders.remove(sourceId, holder) else holders.remove(sourceId, holder)
                compositor.setGifLayerStatus(sourceId, StudioCanvasCompositor.GifLayerStatus.ERROR)
                onStagedReady?.invoke(sourceId)
                if (!holder.isStaged) {
                    mainHandler.post {
                        Toast.makeText(context, "Failed to load GIF", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun scheduleNextFrame(holder: GifHolder) {
        if (holder.isReleased || holder.isStaged || !holder.isPlaying || holders[holder.sourceId] !== holder) return

        holder.frameRunnable?.let { decodeHandler?.removeCallbacks(it) }

        val runnable = object : Runnable {
            override fun run() {
                if (holder.isReleased || holder.isStaged || !holder.isPlaying || holders[holder.sourceId] !== holder) return
                try {
                    val decoder = synchronized(holder) {
                        if (holder.isReleased) null else holder.decoder
                    } ?: return

                    decoder.advance()
                    if (holder.isReleased || holder.isStaged || !holder.isPlaying || holders[holder.sourceId] !== holder) return

                    val frame = decoder.nextFrame
                    if (frame != null && !frame.isRecycled && !holder.isReleased) {
                        holder.outputBuffers.copyFrame(frame, holder.targetMaxWidth, holder.targetMaxHeight)?.let { buffered ->
                            compositor.updateGifFrame(holder.sourceId, buffered)
                        }
                    }

                    val delay = decoder.nextDelay.coerceIn(20, 1000)
                    if (!holder.isReleased && !holder.isStaged && holder.isPlaying && holders[holder.sourceId] === holder) {
                        decodeHandler?.postDelayed(this, delay.toLong())
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "Error rendering next GIF frame for ${holder.sourceId}: ${e.message}")
                }
            }
        }

        holder.frameRunnable = runnable
        if (!holder.isReleased) {
            decodeHandler?.post(runnable)
        }
    }

    private fun updatePlaybackState(holder: GifHolder, source: SourceEntity, restartFromStart: Boolean) {
        if (holder.isReleased) return
        val desiredPlay = parseIsPlaying(source.configJson)
        holder.desiredPlaying = desiredPlay
        val shouldPlay = desiredPlay && !isGloballyPaused
        val stateChanged = holder.isPlaying != shouldPlay
        holder.isPlaying = shouldPlay

        if (shouldPlay && (restartFromStart || stateChanged)) {
            if (restartFromStart) {
                holder.frameRunnable?.let { decodeHandler?.removeCallbacks(it) }
                decodeHandler?.post {
                    if (holder.isReleased || holders[holder.sourceId] !== holder) return@post
                    try {
                        synchronized(holder) {
                            holder.decoder?.resetFrameIndex()
                        }
                        if (holder.isPlaying && holder.numFrames > 1) {
                            scheduleNextFrame(holder)
                        }
                    } catch (e: Throwable) {
                        Log.w(TAG, "Error resetting GIF frame index for ${holder.sourceId}: ${e.message}")
                    }
                }
            } else if (holder.numFrames > 1) {
                scheduleNextFrame(holder)
            }
        } else if (!shouldPlay && stateChanged) {
            holder.frameRunnable?.let { decodeHandler?.removeCallbacks(it) }
        }
    }

    private fun loadGifBytes(uriStr: String): ByteArray? {
        return try {
            val uri = Uri.parse(uriStr)
            val inputStream: InputStream? = if (uri.scheme == "file" || uri.scheme == null) {
                FileInputStream(File(uri.path ?: uriStr))
            } else {
                context.contentResolver.openInputStream(uri)
            }
            inputStream?.use { it.readBytes() }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to read GIF bytes from $uriStr: ${e.message}")
            null
        }
    }

    private fun parseGifUri(configJson: String): String? {
        return try {
            val json = JSONObject(configJson)
            json.optString("gifUri").takeIf { it.isNotEmpty() }
                ?: json.optString("imageUri").takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        }
    }

    private fun parseIsPlaying(configJson: String): Boolean {
        return try {
            val json = JSONObject(configJson)
            if (json.has("isPlaying")) json.optBoolean("isPlaying", true) else json.optBoolean("playing", true)
        } catch (e: Exception) {
            true
        }
    }

    /**
     * Toggles play/pause state for a specific GIF layer.
     */
    fun setPlaying(sourceId: Long, playing: Boolean) {
        val holder = holders[sourceId] ?: return
        if (holder.isReleased) return
        holder.desiredPlaying = playing
        val effectivePlaying = playing && !isGloballyPaused
        if (holder.isPlaying != effectivePlaying) {
            holder.isPlaying = effectivePlaying
            if (effectivePlaying && holder.numFrames > 1) {
                scheduleNextFrame(holder)
            } else {
                holder.frameRunnable?.let { decodeHandler?.removeCallbacks(it) }
            }
        }
    }

    fun isPlaying(sourceId: Long): Boolean {
        return holders[sourceId]?.isPlaying ?: true
    }

    @Synchronized
    fun pauseAll() {
        isGloballyPaused = true
        for (holder in holders.values) {
            if (holder.isReleased) continue
            holder.isPlaying = false
            holder.frameRunnable?.let { decodeHandler?.removeCallbacks(it) }
        }
    }

    @Synchronized
    fun resumeAll() {
        isGloballyPaused = false
        for (holder in holders.values) {
            if (holder.isReleased) continue
            if (holder.desiredPlaying && !holder.isPlaying) {
                holder.isPlaying = true
                if (holder.numFrames > 1) {
                    scheduleNextFrame(holder)
                }
            }
        }
    }

    fun configurePauseScreenMedia(mediaPath: String?) {
        val prev = pauseScreenHolder
        if (prev != null) {
            prev.isReleased = true
            prev.isPlaying = false
            prev.frameRunnable?.let { decodeHandler?.removeCallbacks(it) }
            prev.frameRunnable = null
            pauseScreenHolder = null
        }

        if (mediaPath.isNullOrBlank()) {
            compositor.clearPauseScreenBitmap()
            return
        }

        val holder = PauseScreenHolder(mediaPath = mediaPath)
        pauseScreenHolder = holder

        decodeHandler?.post {
            if (holder.isReleased || pauseScreenHolder !== holder) return@post
            try {
                val file = File(mediaPath)
                if (!file.exists() || !file.canRead()) {
                    Log.w(TAG, "Pause screen file missing/unreadable: $mediaPath")
                    compositor.clearPauseScreenBitmap()
                    return@post
                }

                if (com.zerolag.livestudio.util.MediaStorageUtil.isGifMedia(mediaPath)) {
                    val bytes = file.readBytes()
                    if (holder.isReleased || pauseScreenHolder !== holder) return@post
                    val parser = GifHeaderParser()
                    parser.setData(bytes)
                    val header = parser.parseHeader()
                    if (header.numFrames <= 0) {
                        Log.w(TAG, "Invalid GIF pause screen (0 frames): $mediaPath")
                        compositor.clearPauseScreenBitmap()
                        return@post
                    }

                    var sampleSize = 1
                    while (header.width / sampleSize > MAX_WIDTH || header.height / sampleSize > MAX_HEIGHT) {
                        sampleSize *= 2
                    }

                    val decoder = StandardGifDecoder(bitmapProvider)
                    decoder.setData(header, java.nio.ByteBuffer.wrap(bytes), sampleSize)
                    decoder.advance()
                    synchronized(holder) {
                        if (holder.isReleased || pauseScreenHolder !== holder) return@post
                        holder.decoder = decoder
                        holder.isGif = true
                    }

                    val firstFrame = decoder.nextFrame
                    if (firstFrame != null && !firstFrame.isRecycled && !holder.isReleased) {
                        holder.outputBuffers.copyFrame(firstFrame)?.let { buffered ->
                            compositor.updatePauseScreenBitmap(buffered)
                        }
                    }
                    if (!holder.isReleased && header.numFrames > 1) {
                        holder.isPlaying = true
                        schedulePauseScreenNextFrame(holder)
                    }
                } else {
                    val bytes = file.readBytes()
                    if (holder.isReleased || pauseScreenHolder !== holder) return@post
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sampleSize = 1
                    while (bounds.outWidth / sampleSize > MAX_WIDTH || bounds.outHeight / sampleSize > MAX_HEIGHT) {
                        sampleSize *= 2
                    }
                    val opts = android.graphics.BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    if (bitmap != null && !holder.isReleased && pauseScreenHolder === holder) {
                        compositor.updatePauseScreenBitmap(bitmap)
                    } else {
                        compositor.clearPauseScreenBitmap()
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Error loading pause screen media: ${e.message}")
                compositor.clearPauseScreenBitmap()
            }
        }
    }

    private fun schedulePauseScreenNextFrame(holder: PauseScreenHolder) {
        if (holder.isReleased || !holder.isPlaying || pauseScreenHolder !== holder) return
        holder.frameRunnable?.let { decodeHandler?.removeCallbacks(it) }

        val runnable = object : Runnable {
            override fun run() {
                if (holder.isReleased || !holder.isPlaying || pauseScreenHolder !== holder) return
                try {
                    val decoder = synchronized(holder) {
                        if (holder.isReleased) null else holder.decoder
                    } ?: return

                    decoder.advance()
                    if (holder.isReleased || !holder.isPlaying || pauseScreenHolder !== holder) return

                    val frame = decoder.nextFrame
                    if (frame != null && !frame.isRecycled && !holder.isReleased) {
                        holder.outputBuffers.copyFrame(frame)?.let { buffered ->
                            compositor.updatePauseScreenBitmap(buffered)
                        }
                    }

                    val delay = decoder.nextDelay.coerceIn(20, 1000)
                    if (!holder.isReleased && holder.isPlaying && pauseScreenHolder === holder) {
                        decodeHandler?.postDelayed(this, delay.toLong())
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "Error rendering next pause screen GIF frame: ${e.message}")
                }
            }
        }
        holder.frameRunnable = runnable
        if (!holder.isReleased) {
            decodeHandler?.post(runnable)
        }
    }

    fun isPauseScreenGifPlaying(): Boolean {
        val h = pauseScreenHolder ?: return false
        return !h.isReleased && h.isGif && h.isPlaying
    }

    private fun releaseGifHolderInternal(holder: GifHolder) {
        holder.isReleased = true
        holder.isPlaying = false
        holder.stagedFirstBitmap = null
        holder.frameRunnable?.let { decodeHandler?.removeCallbacks(it) }
        holder.frameRunnable = null
        compositor.clearGifFrame(holder.sourceId)

        decodeHandler?.post {
            synchronized(holder) {
                try {
                    holder.decoder?.clear()
                    holder.decoder = null
                } catch (e: Throwable) {
                    Log.w(TAG, "Error cleaning GIF decoder for ${holder.sourceId}: ${e.message}")
                }
            }
            compositor.clearGifFrame(holder.sourceId)
            holder.outputBuffers.recycle()
        }
    }

    fun releaseSource(sourceId: Long) {
        stagedHolders.remove(sourceId)?.let { releaseStagedHolder(it) }
        val holder = holders.remove(sourceId) ?: return
        releaseGifHolderInternal(holder)
    }

    fun releaseAll() {
        cancelStagedSources()
        for (id in holders.keys.toList()) {
            releaseSource(id)
        }
        compositor.clearAllGifFrames()
    }

    fun destroy() {
        releaseAll()
        val prevPause = pauseScreenHolder
        if (prevPause != null) {
            prevPause.isReleased = true
            prevPause.isPlaying = false
            prevPause.frameRunnable?.let { decodeHandler?.removeCallbacks(it) }
            pauseScreenHolder = null
            compositor.clearPauseScreenBitmap()
            prevPause.outputBuffers.recycle()
        }
        synchronized(poolLock) {
            while (bitmapPool.isNotEmpty()) {
                bitmapPool.removeFirst().recycle()
            }
        }
        decodeThread?.quitSafely()
        decodeThread = null
        decodeHandler = null
    }
}
