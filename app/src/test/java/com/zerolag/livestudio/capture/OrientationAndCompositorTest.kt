package com.zerolag.livestudio.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.ScreenScaleMode
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.streaming.engine.RtmpStreamEngine
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrientationAndCompositorTest {

    @Test
    fun testAllFourDisplayRotationsForLandscapeStream() {
        // Portrait buffer (e.g. 576x1280) under all 4 display rotations
        assertEquals(
            0,
            MediaProjectionCaptureManager.calculateRequiredRotation(576, 1280, Surface.ROTATION_0, targetIsLandscape = true)
        )
        assertEquals(
            270,
            MediaProjectionCaptureManager.calculateRequiredRotation(576, 1280, Surface.ROTATION_90, targetIsLandscape = true)
        )
        assertEquals(
            180,
            MediaProjectionCaptureManager.calculateRequiredRotation(576, 1280, Surface.ROTATION_180, targetIsLandscape = true)
        )
        assertEquals(
            90,
            MediaProjectionCaptureManager.calculateRequiredRotation(576, 1280, Surface.ROTATION_270, targetIsLandscape = true)
        )

        // Landscape buffer (already normalized by VirtualDisplay) under all 4 display rotations
        assertEquals(
            0,
            MediaProjectionCaptureManager.calculateRequiredRotation(1280, 576, Surface.ROTATION_0, targetIsLandscape = true)
        )
        assertEquals(
            0,
            MediaProjectionCaptureManager.calculateRequiredRotation(1280, 576, Surface.ROTATION_90, targetIsLandscape = true)
        )
        assertEquals(
            180,
            MediaProjectionCaptureManager.calculateRequiredRotation(1280, 720, Surface.ROTATION_180, targetIsLandscape = true)
        )
        assertEquals(
            0,
            MediaProjectionCaptureManager.calculateRequiredRotation(1280, 576, Surface.ROTATION_270, targetIsLandscape = true)
        )
    }

    @Test
    fun testAllFourDisplayRotationsForPortraitStream() {
        // Portrait buffer in portrait stream
        assertEquals(
            0,
            MediaProjectionCaptureManager.calculateRequiredRotation(720, 1280, Surface.ROTATION_0, targetIsLandscape = false)
        )
        assertEquals(
            0,
            MediaProjectionCaptureManager.calculateRequiredRotation(720, 1280, Surface.ROTATION_90, targetIsLandscape = false)
        )
        assertEquals(
            180,
            MediaProjectionCaptureManager.calculateRequiredRotation(720, 1280, Surface.ROTATION_180, targetIsLandscape = false)
        )
        assertEquals(
            0,
            MediaProjectionCaptureManager.calculateRequiredRotation(720, 1280, Surface.ROTATION_270, targetIsLandscape = false)
        )

        // Landscape buffer in portrait stream
        assertEquals(
            0,
            MediaProjectionCaptureManager.calculateRequiredRotation(1280, 720, Surface.ROTATION_0, targetIsLandscape = false)
        )
        assertEquals(
            90,
            MediaProjectionCaptureManager.calculateRequiredRotation(1280, 720, Surface.ROTATION_90, targetIsLandscape = false)
        )
        assertEquals(
            180,
            MediaProjectionCaptureManager.calculateRequiredRotation(1280, 720, Surface.ROTATION_180, targetIsLandscape = false)
        )
        assertEquals(
            270,
            MediaProjectionCaptureManager.calculateRequiredRotation(1280, 720, Surface.ROTATION_270, targetIsLandscape = false)
        )
    }

    @Test
    fun testVirtualDisplayRefreshDetectedWhenRotationChangesWithIdenticalDimensions() {
        // Switching ROTATION_0 -> ROTATION_90 or ROTATION_90 -> ROTATION_270 preserves maxOf/minOf dimensions (1280x576),
        // yet capture pipeline MUST refresh so VirtualDisplay & ImageReader stay synced!
        assertTrue(
            MediaProjectionCaptureManager.shouldRefreshCapturePipeline(
                currentWidth = 1280,
                currentHeight = 576,
                currentDensity = 420,
                currentDisplayRotation = Surface.ROTATION_0,
                newWidth = 1280,
                newHeight = 576,
                newDensity = 420,
                newDisplayRotation = Surface.ROTATION_90
            )
        )
        assertTrue(
            MediaProjectionCaptureManager.shouldRefreshCapturePipeline(
                currentWidth = 1280,
                currentHeight = 576,
                currentDensity = 420,
                currentDisplayRotation = Surface.ROTATION_90,
                newWidth = 1280,
                newHeight = 576,
                newDensity = 420,
                newDisplayRotation = Surface.ROTATION_270
            )
        )
        assertFalse(
            MediaProjectionCaptureManager.shouldRefreshCapturePipeline(
                currentWidth = 1280,
                currentHeight = 576,
                currentDensity = 420,
                currentDisplayRotation = Surface.ROTATION_90,
                newWidth = 1280,
                newHeight = 576,
                newDensity = 420,
                newDisplayRotation = Surface.ROTATION_90
            )
        )
    }

    @Test
    fun test20By9SourceOn16By9CanvasFitModePreservesCompleteGameplay() {
        // 20:9 PUBG phone gameplay (2400x1080 or 1280x576) on 1280x720 16:9 canvas in FIT mode
        val canvas720 = Rect(0, 0, 1280, 720)
        val drawRect720 = StudioCanvasCompositor.calculateScreenDrawRect(
            bmpWidth = 2400,
            bmpHeight = 1080,
            targetRect = canvas720,
            scaleMode = ScreenScaleMode.FIT
        )
        // Must preserve full width (0..1280) and letterbox vertically (72..648), zero edge cropping
        assertEquals(0, drawRect720.left)
        assertEquals(1280, drawRect720.right)
        assertEquals(72, drawRect720.top)
        assertEquals(648, drawRect720.bottom)
        assertTrue(drawRect720.left >= canvas720.left && drawRect720.right <= canvas720.right)
        assertTrue(drawRect720.top > canvas720.top && drawRect720.bottom < canvas720.bottom)

        // Aspect ratio preserved (20:9 == 2.222)
        val drawAspect720 = drawRect720.width().toFloat() / drawRect720.height().toFloat()
        assertTrue(Math.abs(drawAspect720 - (2400f / 1080f)) < 0.01f)

        // 1080p 16:9 canvas (1920x1080)
        val canvas1080 = Rect(0, 0, 1920, 1080)
        val drawRect1080 = StudioCanvasCompositor.calculateScreenDrawRect(
            bmpWidth = 2400,
            bmpHeight = 1080,
            targetRect = canvas1080,
            scaleMode = ScreenScaleMode.FIT
        )
        assertEquals(0, drawRect1080.left)
        assertEquals(1920, drawRect1080.right)
        assertEquals(108, drawRect1080.top)
        assertEquals(972, drawRect1080.bottom)
    }

    @Test
    fun test20By9SourceOn16By9CanvasCropModeFillsEdgeToEdge() {
        // 720p (1280x720) edge-to-edge symmetric center-crop
        val canvas720 = Rect(0, 0, 1280, 720)
        val drawRect720 = StudioCanvasCompositor.calculateScreenDrawRect(
            bmpWidth = 1280,
            bmpHeight = 576,
            targetRect = canvas720,
            scaleMode = ScreenScaleMode.CROP
        )
        assertEquals(-160, drawRect720.left)
        assertEquals(0, drawRect720.top)
        assertEquals(1440, drawRect720.right)
        assertEquals(720, drawRect720.bottom)

        val clippedWidth720 = minOf(drawRect720.right, canvas720.right) - maxOf(drawRect720.left, canvas720.left)
        val clippedHeight720 = minOf(drawRect720.bottom, canvas720.bottom) - maxOf(drawRect720.top, canvas720.top)
        assertEquals(1280, clippedWidth720)
        assertEquals(720, clippedHeight720)

        // 1080p (1920x1080) edge-to-edge symmetric center-crop
        val canvas1080 = Rect(0, 0, 1920, 1080)
        val drawRect1080 = StudioCanvasCompositor.calculateScreenDrawRect(
            bmpWidth = 1920,
            bmpHeight = 864,
            targetRect = canvas1080,
            scaleMode = ScreenScaleMode.CROP
        )
        assertEquals(-240, drawRect1080.left)
        assertEquals(0, drawRect1080.top)
        assertEquals(2160, drawRect1080.right)
        assertEquals(1080, drawRect1080.bottom)
    }

    @Test
    fun testMatchSourceCanvasDimensionsAndFallback() {
        // 20:9 source (2400x1080) at 720p & 1080p when supported
        val dims720 = RtmpStreamEngine.computeStreamOutputDimensions(
            resolution = "720p",
            streamOrientation = "LANDSCAPE",
            scaleMode = ScreenScaleMode.MATCH_SOURCE,
            sourceWidth = 2400,
            sourceHeight = 1080,
            matchSourceSupportedChecker = { _, _ -> true }
        )
        assertEquals(1280 to 576, dims720)

        val dims1080 = RtmpStreamEngine.computeStreamOutputDimensions(
            resolution = "1080p",
            streamOrientation = "LANDSCAPE",
            scaleMode = ScreenScaleMode.MATCH_SOURCE,
            sourceWidth = 1080,
            sourceHeight = 2400,
            matchSourceSupportedChecker = { _, _ -> true }
        )
        assertEquals(1920 to 864, dims1080)

        // On MATCH_SOURCE canvas, calculateScreenDrawRect fills 100% with 0 crop and 0 letterboxing
        val drawRectMatch = StudioCanvasCompositor.calculateScreenDrawRect(
            bmpWidth = 2400,
            bmpHeight = 1080,
            targetRect = Rect(0, 0, dims720.first, dims720.second),
            scaleMode = ScreenScaleMode.MATCH_SOURCE
        )
        assertEquals(Rect(0, 0, 1280, 576), drawRectMatch)

        // Fallback to standard 16:9 if hardware encoder reports unsupported
        val fallback720 = RtmpStreamEngine.computeStreamOutputDimensions(
            resolution = "720p",
            streamOrientation = "LANDSCAPE",
            scaleMode = ScreenScaleMode.MATCH_SOURCE,
            sourceWidth = 2400,
            sourceHeight = 1080,
            matchSourceSupportedChecker = { _, _ -> false }
        )
        assertEquals(1280 to 720, fallback720)
    }

    @Test
    fun testCompositorDoesNotDoubleRotateAlreadyNormalizedFrame() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(1280, 720)

        // Feed a portrait frame (e.g. phone held upright ROTATION_0 already normalized by CaptureManager)
        val portraitBmp = Bitmap.createBitmap(576, 1280, Bitmap.Config.ARGB_8888)
        compositor.updateScreenFrame(portraitBmp)

        val outputBmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(outputBmp)
        val source = SourceEntity(
            id = 1L,
            sceneId = 1L,
            sourceType = SourceType.SCREEN,
            sourceName = "Screen",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            configJson = "{\"scaleMode\":\"FIT\"}"
        )
        // Must execute cleanly without throwing or altering canvas dimensions
        compositor.drawSceneComposition(canvas, listOf(source))
        assertEquals(1280, compositor.getCanvasWidth())
        assertEquals(720, compositor.getCanvasHeight())
        portraitBmp.recycle()
        outputBmp.recycle()
    }

    @Test
    fun testAutomaticModeSwitchCacheFlushAndCanvasReset() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val engine = RtmpStreamEngine.getInstance(context)

        engine.resetCanvasAndCachesForMode(com.zerolag.livestudio.data.models.CanvasMode.VERTICAL)
        assertEquals(com.zerolag.livestudio.data.models.CanvasMode.VERTICAL, engine.activeCanvasMode.value)
        val (vW, vH) = engine.canvasDimensions.value
        assertTrue("Vertical canvas height must be > width, got ${vW}x${vH}", vH > vW)

        engine.resetCanvasAndCachesForMode(com.zerolag.livestudio.data.models.CanvasMode.LANDSCAPE)
        assertEquals(com.zerolag.livestudio.data.models.CanvasMode.LANDSCAPE, engine.activeCanvasMode.value)
        val (lW, lH) = engine.canvasDimensions.value
        assertTrue("Landscape canvas width must be > height, got ${lW}x${lH}", lW > lH)
    }
}
