package com.zerolag.livestudio.capture

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executors

class CameraCaptureManager(private val context: Context) {

    companion object {
        private const val TAG = "CameraCaptureManager"
        private const val MIN_FRAME_INTERVAL_MS = 30L // Cap camera frame analysis at ~30 FPS
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var lastFrameTimeMs = 0L

    fun startCamera(
        lifecycleOwner: LifecycleOwner,
        isFrontCamera: Boolean = true,
        onFrameCaptured: (Bitmap) -> Unit
    ) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            try {
                cameraProvider = cameraProviderFuture.get()
                cameraProvider?.unbindAll()

                val cameraSelector = if (isFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                    try {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastFrameTimeMs < MIN_FRAME_INTERVAL_MS) {
                            imageProxy.close()
                            return@setAnalyzer
                        }
                        lastFrameTimeMs = now

                        val rawBitmap = imageProxy.toBitmap()
                        val rotation = imageProxy.imageInfo.rotationDegrees
                        val matrix = android.graphics.Matrix()
                        if (rotation != 0) {
                            matrix.postRotate(rotation.toFloat())
                        }
                        if (isFrontCamera) {
                            matrix.postScale(-1f, 1f)
                        }

                        val finalBitmap = if (!matrix.isIdentity) {
                            Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
                        } else {
                            rawBitmap
                        }

                        onFrameCaptured(finalBitmap)
                    } catch (e: Exception) {
                        Log.w(TAG, "Camera frame process exception: ${e.message}")
                    } finally {
                        imageProxy.close()
                    }
                }

                cameraProvider?.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    imageAnalysis
                )
                Log.i(TAG, "CameraX bound and capturing optimized frames")
            } catch (e: Exception) {
                Log.e(TAG, "CameraX bind error: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun stopCamera() {
        try {
            cameraProvider?.unbindAll()
        } catch (e: Exception) {
            Log.w(TAG, "Stop camera error: ${e.message}")
        }
    }
}
