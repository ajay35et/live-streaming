package com.zerolag.livestudio.streaming.encoder

import kotlin.math.max

/**
 * Thread-safe, zero-allocation PCM16 circular frame buffer decoupling blocking AudioRecord capture
 * threads from the fixed-cadence 1024-frame mixer/AAC encoder thread.
 *
 * - Default capacity: ~250 ms at [sampleRateHz].
 * - Overrun protection: if unread buffered frames exceed [overrunThresholdMs] (~120 ms) or the ring
 *   would overflow, the oldest frames are dropped down to [overrunTrimTargetMs] and [overrunCount]
 *   is incremented.
 * - Underrun handling: if fewer than [requestedFrames] are available on read, the remaining tail in
 *   the destination array is zero-padded (silence) without shifting subsequent real samples, and
 *   [underrunCount] is incremented when [countUnderrun] is true.
 */
class AudioRingBuffer(
    val sampleRateHz: Int,
    val channels: Int,
    capacityMs: Int = DEFAULT_CAPACITY_MS,
    overrunThresholdMs: Int = DEFAULT_OVERRUN_THRESHOLD_MS,
    overrunTrimTargetMs: Int = DEFAULT_OVERRUN_TRIM_TARGET_MS
) {
    companion object {
        const val DEFAULT_CAPACITY_MS = 250
        const val DEFAULT_OVERRUN_THRESHOLD_MS = 120
        const val DEFAULT_OVERRUN_TRIM_TARGET_MS = 45
    }

    private val ch = channels.coerceIn(1, 2)
    val capacityFrames: Int = max(2048, (sampleRateHz.coerceAtLeast(8000) * capacityMs) / 1000)
    private val maxLagFrames: Int = max(1024, (sampleRateHz.coerceAtLeast(8000) * overrunThresholdMs) / 1000)
        .coerceAtMost(capacityFrames)
    private val trimTargetFrames: Int = max(1024, (sampleRateHz.coerceAtLeast(8000) * overrunTrimTargetMs) / 1000)
        .coerceAtMost(maxLagFrames)

    private val buffer = ShortArray(capacityFrames * ch)
    private val lock = Any()

    private var writeFrameIdx = 0
    private var readFrameIdx = 0
    private var bufferedFrames = 0

    @Volatile
    var underrunCount: Long = 0L
        private set

    @Volatile
    var overrunCount: Long = 0L
        private set

    fun availableFrames(): Int = synchronized(lock) { bufferedFrames }

    fun clear() {
        synchronized(lock) {
            writeFrameIdx = 0
            readFrameIdx = 0
            bufferedFrames = 0
            buffer.fill(0)
        }
    }

    fun resetCounters() {
        underrunCount = 0L
        overrunCount = 0L
    }

    /**
     * Writes [frameCount] interleaved PCM16 frames from [src] starting at [srcOffsetSamples].
     * Never allocates. Drops oldest frames if buffer exceeds [maxLagFrames] or [capacityFrames].
     */
    fun writeFrames(src: ShortArray, frameCount: Int, srcOffsetSamples: Int = 0) {
        if (frameCount <= 0) return
        val maxAvailFromSrc = ((src.size - srcOffsetSamples) / ch).coerceAtLeast(0)
        val totalFramesToWrite = minOf(frameCount, maxAvailFromSrc)
        if (totalFramesToWrite <= 0) return

        synchronized(lock) {
            var inputFrameOffset = 0
            var framesToCopy = totalFramesToWrite
            var hadOverrun = false

            // If incoming block itself exceeds capacity, keep only the newest capacityFrames
            if (framesToCopy > capacityFrames) {
                inputFrameOffset += framesToCopy - capacityFrames
                framesToCopy = capacityFrames
                hadOverrun = true
            }

            // If adding framesToCopy would exceed capacity or maxLagFrames, drop oldest frames
            val projected = bufferedFrames + framesToCopy
            if (projected > capacityFrames || projected > maxLagFrames) {
                val targetAfterWrite = trimTargetFrames.coerceAtMost(capacityFrames)
                if (framesToCopy >= targetAfterWrite) {
                    inputFrameOffset += framesToCopy - targetAfterWrite
                    framesToCopy = targetAfterWrite
                    readFrameIdx = writeFrameIdx
                    bufferedFrames = 0
                } else {
                    val targetExisting = targetAfterWrite - framesToCopy
                    val dropFrames = (bufferedFrames - targetExisting).coerceAtLeast(0)
                    if (dropFrames > 0) {
                        readFrameIdx = (readFrameIdx + dropFrames) % capacityFrames
                        bufferedFrames -= dropFrames
                    }
                }
                hadOverrun = true
            }

            // Safety guard if still over capacity
            val overflow = bufferedFrames + framesToCopy - capacityFrames
            if (overflow > 0) {
                readFrameIdx = (readFrameIdx + overflow) % capacityFrames
                bufferedFrames -= overflow
                hadOverrun = true
            }

            if (hadOverrun) {
                overrunCount++
            }

            val firstChunkFrames = minOf(framesToCopy, capacityFrames - writeFrameIdx)
            val secondChunkFrames = framesToCopy - firstChunkFrames
            val srcStartSample = srcOffsetSamples + inputFrameOffset * ch

            System.arraycopy(
                src,
                srcStartSample,
                buffer,
                writeFrameIdx * ch,
                firstChunkFrames * ch
            )
            if (secondChunkFrames > 0) {
                System.arraycopy(
                    src,
                    srcStartSample + firstChunkFrames * ch,
                    buffer,
                    0,
                    secondChunkFrames * ch
                )
            }

            writeFrameIdx = (writeFrameIdx + framesToCopy) % capacityFrames
            bufferedFrames += framesToCopy
        }
    }

    /**
     * Reads up to [requestedFrames] frames into [dst] starting at index 0.
     * On underrun, zero-pads only the missing tail `[copiedFrames * ch ..< requestedFrames * ch)`
     * and increments [underrunCount] if [countUnderrun] is true.
     * Returns the number of real frames copied.
     */
    fun readFrames(dst: ShortArray, requestedFrames: Int, countUnderrun: Boolean = true): Int {
        if (requestedFrames <= 0) return 0
        val maxDstFrames = dst.size / ch
        val req = minOf(requestedFrames, maxDstFrames)
        if (req <= 0) return 0

        var copied = 0
        synchronized(lock) {
            copied = minOf(req, bufferedFrames)
            if (copied > 0) {
                val firstChunkFrames = minOf(copied, capacityFrames - readFrameIdx)
                val secondChunkFrames = copied - firstChunkFrames
                System.arraycopy(
                    buffer,
                    readFrameIdx * ch,
                    dst,
                    0,
                    firstChunkFrames * ch
                )
                if (secondChunkFrames > 0) {
                    System.arraycopy(
                        buffer,
                        0,
                        dst,
                        firstChunkFrames * ch,
                        secondChunkFrames * ch
                    )
                }
                readFrameIdx = (readFrameIdx + copied) % capacityFrames
                bufferedFrames -= copied
            }
        }

        if (copied < req) {
            val zeroFrom = copied * ch
            val zeroTo = req * ch
            for (i in zeroFrom until zeroTo) {
                dst[i] = 0
            }
            if (countUnderrun) {
                underrunCount++
            }
        }
        return copied
    }
}
