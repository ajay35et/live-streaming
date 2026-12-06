package com.zerolag.livestudio.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.zerolag.livestudio.data.models.SourceEntity
import com.zerolag.livestudio.data.models.SourceType
import com.zerolag.livestudio.studio.compositor.StudioCanvasCompositor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompositorPixelGraphicsTest {

    @Test
    fun testCompositorAllowsLiveUpdatingGameplayBehindOverlayDetectsBlackHoleAndRespectsHoldFrame() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("floating_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val compositor = StudioCanvasCompositor(context)
        compositor.setCanvasSize(400, 200)

        var detectedBlackHoleCount = 0
        compositor.onCaptureBlackHoleDetected = {
            detectedBlackHoleCount++
        }

        val screenSource = listOf(
            SourceEntity(
                id = 1L,
                sceneId = 1L,
                sourceType = SourceType.SCREEN,
                sourceName = "Screen",
                posX = 0f,
                posY = 0f,
                width = 1f,
                height = 1f,
                isVisible = true,
                configJson = "{\"scaleMode\":\"FIT\"}"
            )
        )

        // 1. Live gameplay frames updating behind active overlay (e.g. Android 14+ Single-App mode):
        //    Must NEVER freeze the region behind the overlay to old frame1 GREEN pixels!
        compositor.setOverlayRect(Rect(160, 80, 240, 120), screenWidth = 400, screenHeight = 200)
        val liveColors = listOf(Color.GREEN, Color.RED, Color.YELLOW, Color.CYAN)
        val outLive = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        for (color in liveColors) {
            val frame = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            compositor.updateScreenFrame(frame)
            compositor.drawSceneComposition(Canvas(outLive), screenSource)
            assertEquals(color, outLive.getPixel(200, 100))
            assertEquals(color, outLive.getPixel(10, 10))
            frame.recycle()
        }
        assertFalse(compositor.overlayDiagnostics.isBlackHoleDetected)
        assertTrue(compositor.overlayDiagnostics.isLivePixelsUpdating)
        assertTrue(compositor.overlayDiagnostics.distinctContentFramesBehindOverlay >= 2L)
        assertEquals(0, detectedBlackHoleCount)

        // 2. Verify NO artificial perimeter fill or pixel reconstruction is applied:
        //    Incoming gameplay pixels inside overlayRect must pass through 1:1 unaltered (never cloned/smeared).
        val outPassthrough = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        for (i in 1..3) {
            val testFrame = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.BLUE)
                val c = Canvas(this)
                c.drawRect(160f, 80f, 240f, 120f, android.graphics.Paint().apply { color = Color.BLACK })
            }
            compositor.updateScreenFrame(testFrame)
            compositor.drawSceneComposition(Canvas(outPassthrough), screenSource)
            // Must NOT fabricate BLUE pixels over the inner rect (proving applySmoothLivePerimeterFill is removed)
            assertEquals(Color.BLACK, outPassthrough.getPixel(200, 100))
            assertEquals(Color.BLUE, outPassthrough.getPixel(10, 10))
            testFrame.recycle()
        }
        assertTrue(compositor.overlayDiagnostics.isBlackHoleDetected)
        assertEquals(1, detectedBlackHoleCount)

        // With FLAG_SECURE removed, real live pixels inside overlayRect update every frame identically
        val magentaCenterFrame = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
            val c = Canvas(this)
            c.drawRect(160f, 80f, 240f, 120f, android.graphics.Paint().apply { color = Color.MAGENTA })
        }
        compositor.updateScreenFrame(magentaCenterFrame)
        compositor.drawSceneComposition(Canvas(outPassthrough), screenSource)
        assertEquals(Color.MAGENTA, outPassthrough.getPixel(200, 100))
        assertEquals(Color.BLUE, outPassthrough.getPixel(10, 10))
        magentaCenterFrame.recycle()
        outPassthrough.recycle()

        // VideoGlFrameGrabber applies vertical Y-flip (-aPosition.y) + uSTMatrix so glReadPixels matches Bitmap top-down orientation
        assertTrue(VideoGlFrameGrabber.VERTEX_SHADER_SOURCE.contains("-aPosition.y"))
        assertTrue(VideoGlFrameGrabber.VERTEX_SHADER_SOURCE.contains("uSTMatrix"))
        assertTrue(VideoGlFrameGrabber.FRAGMENT_SHADER_SOURCE.contains("samplerExternalOES"))

        // Clearing masking state resets diagnostics completely
        compositor.clearOverlayMasking()
        assertFalse(compositor.overlayDiagnostics.isOverlayActive)
        assertFalse(compositor.overlayDiagnostics.isBlackHoleDetected)
        assertNull(compositor.overlayDiagnostics.mappedBufferMaskRect)

        // 3. Hold screen frame (Studio foreground privacy): freezes preview while enabled, resumes when disabled
        val blueFrame = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val redFrame = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        compositor.updateScreenFrame(blueFrame)
        compositor.setHoldScreenFrame(true)
        compositor.updateScreenFrame(redFrame)

        val outHeld = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outHeld), screenSource)
        assertEquals(Color.BLUE, outHeld.getPixel(10, 10))

        compositor.setHoldScreenFrame(false)
        compositor.updateScreenFrame(redFrame)
        val outResumed = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outResumed), screenSource)
        assertEquals(Color.RED, outResumed.getPixel(10, 10))

        // 4. Video layer readiness: INITIALIZING shows no solid #1E1B4B purple box; READY renders video pixels
        compositor.setCanvasSize(640, 360)
        val videoSource = SourceEntity(
            id = 55L,
            sceneId = 1L,
            sourceType = SourceType.VIDEO,
            sourceName = "Test Video",
            posX = 0f,
            posY = 0f,
            width = 1f,
            height = 1f,
            isVisible = true,
            configJson = "{\"videoUri\":\"/nonexistent/video.mp4\",\"loop\":true,\"isPlaying\":true}"
        )
        compositor.setVideoLayerStatus(55L, StudioCanvasCompositor.VideoLayerStatus.INITIALIZING)
        val outVideoInit = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outVideoInit), listOf(videoSource))
        assertEquals(Color.parseColor("#090B12"), outVideoInit.getPixel(10, 10))

        val greenVideoFrame = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        compositor.updateVideoFrame(55L, greenVideoFrame)
        assertEquals(StudioCanvasCompositor.VideoLayerStatus.READY, compositor.getVideoLayerStatus(55L))
        val outVideoReady = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        compositor.drawSceneComposition(Canvas(outVideoReady), listOf(videoSource))
        assertEquals(Color.GREEN, outVideoReady.getPixel(320, 180))

        blueFrame.recycle()
        redFrame.recycle()
        greenVideoFrame.recycle()
        outLive.recycle()
        outHeld.recycle()
        outResumed.recycle()
        outVideoInit.recycle()
        outVideoReady.recycle()
        compositor.clearAllVideoFrames()
        compositor.clearScreenFrame()
    }
}
