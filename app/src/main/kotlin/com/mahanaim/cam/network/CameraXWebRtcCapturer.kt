package com.mahanaim.cam.network

import android.content.Context
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.JavaI420Buffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** CameraX capture adapter that forwards YUV frames into a WebRTC VideoSource. */
internal class CameraXWebRtcCapturer(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val videoSource: VideoSource,
    private val onCameraChanged: (Boolean) -> Unit,
    private val onStatus: (String) -> Unit
) {
    companion object {
        private const val TAG = "MahanaimCAM/CameraX"
    }

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val frameObserver = videoSource.capturerObserver
    private val stopped = AtomicBoolean(false)
    private val observerStarted = AtomicBoolean(false)
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var camera: Camera? = null
    private var frontFacing = false
    private var width = 1280
    private var height = 720
    private var zoomRatio = 1f
    private var maxZoomRatio = 1f

    // Reused row buffers avoid allocating temporary arrays for every image row.
    // The analyzer runs on a single thread, so these buffers are not shared concurrently.
    private var sourceRowScratch = ByteArray(0)
    private var outputRowScratch = ByteArray(0)

    fun start(initialWidth: Int, initialHeight: Int): Boolean {
        width = initialWidth
        height = initialHeight
        return try {
            val future = ProcessCameraProvider.getInstance(context)
            val cameraProvider = future.get(15, TimeUnit.SECONDS)
            provider = cameraProvider
            frameObserver.onCapturerStarted(true)
            observerStarted.set(true)
            val started = bindCamera(front = false)
            if (!started && observerStarted.compareAndSet(true, false)) {
                frameObserver.onCapturerStopped()
            }
            started
        } catch (error: Exception) {
            Log.e(TAG, "CameraX startup failed", error)
            onStatus("Camera startup failed: ${error.localizedMessage ?: "unknown error"}")
            false
        }
    }

    @Synchronized
    private fun bindCamera(front: Boolean): Boolean {
        if (stopped.get()) return false
        val cameraProvider = provider ?: return false
        return try {
            val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA
                else CameraSelector.DEFAULT_BACK_CAMERA
            if (!cameraProvider.hasCamera(selector)) {
                onStatus(if (front) "Front camera unavailable" else "Rear camera unavailable")
                return false
            }

            analysis?.clearAnalyzer()
            analysis?.let { cameraProvider.unbind(it) }

            val useCase = ImageAnalysis.Builder()
                .setTargetResolution(Size(width, height))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            useCase.setAnalyzer(analysisExecutor) { image -> processFrame(image) }

            val boundCamera = runOnMainAndWait {
                cameraProvider.bindToLifecycle(lifecycleOwner, selector, useCase)
            }
            analysis = useCase
            camera = boundCamera
            frontFacing = front
            boundCamera.cameraInfo.zoomState.observe(lifecycleOwner) { state ->
                if (state != null) {
                    zoomRatio = state.zoomRatio
                    maxZoomRatio = state.maxZoomRatio.coerceAtLeast(1f)
                }
            }
            onCameraChanged(front)
            onStatus(if (front) "Front camera active" else "Rear camera active")
            true
        } catch (error: Exception) {
            Log.e(TAG, "Unable to bind CameraX use case", error)
            onStatus("Unable to start camera: ${error.localizedMessage ?: "unknown error"}")
            false
        }
    }

    private fun processFrame(image: ImageProxy) {
        try {
            if (stopped.get() || image.format != android.graphics.ImageFormat.YUV_420_888) return
            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]
            val w = image.width
            val h = image.height
            val buffer = JavaI420Buffer.allocate(w, h)
            copyPlane(yPlane, w, h, buffer.dataY, buffer.strideY)
            copyPlane(uPlane, (w + 1) / 2, (h + 1) / 2, buffer.dataU, buffer.strideU)
            copyPlane(vPlane, (w + 1) / 2, (h + 1) / 2, buffer.dataV, buffer.strideV)

            val frame = VideoFrame(buffer, image.imageInfo.rotationDegrees, image.imageInfo.timestamp)
            frameObserver.onFrameCaptured(frame)
            frame.release()
        } catch (error: Exception) {
            Log.e(TAG, "Frame conversion failed", error)
        } finally {
            image.close()
        }
    }

    private fun copyPlane(
        source: ImageProxy.PlaneProxy,
        width: Int,
        height: Int,
        destination: java.nio.ByteBuffer,
        destinationStride: Int
    ) {
        val input = source.buffer.duplicate()
        val rowStride = source.rowStride
        val pixelStride = source.pixelStride
        val sourceBytesPerRow = (width - 1) * pixelStride + 1

        if (sourceRowScratch.size < sourceBytesPerRow) {
            sourceRowScratch = ByteArray(sourceBytesPerRow)
        }
        if (outputRowScratch.size < width) {
            outputRowScratch = ByteArray(width)
        }

        val output = destination.duplicate()

        for (row in 0 until height) {
            input.position(row * rowStride)
            input.get(sourceRowScratch, 0, sourceBytesPerRow)

            if (pixelStride == 1) {
                // The luma plane is normally contiguous: copy an entire row at once.
                output.position(row * destinationStride)
                output.put(sourceRowScratch, 0, width)
            } else {
                // Chroma planes commonly have pixelStride=2 (interleaved UV).
                // Deinterleave into a reusable row, then perform one bulk buffer write.
                var sourceIndex = 0
                for (column in 0 until width) {
                    outputRowScratch[column] = sourceRowScratch[sourceIndex]
                    sourceIndex += pixelStride
                }
                output.position(row * destinationStride)
                output.put(outputRowScratch, 0, width)
            }
        }
    }

    fun switchCamera(): Boolean = bindCamera(!frontFacing)

    @Synchronized
    fun setCaptureFormat(newWidth: Int, newHeight: Int): Boolean {
        if (stopped.get() || newWidth <= 0 || newHeight <= 0) return false
        width = newWidth
        height = newHeight
        return bindCamera(frontFacing)
    }

    fun setZoomRatio(value: Float): Boolean {
        val activeCamera = camera ?: return false
        val clamped = value.coerceIn(1f, maxZoomRatio)
        return try {
            activeCamera.cameraControl.setZoomRatio(clamped)
            true
        } catch (error: Exception) {
            Log.e(TAG, "Zoom request failed", error)
            false
        }
    }

    fun currentZoomRatio(): Float = zoomRatio
    fun maximumZoomRatio(): Float = maxZoomRatio
    fun isFrontCamera(): Boolean = frontFacing

    @Synchronized
    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        analysis?.clearAnalyzer()
        val oldProvider = provider
        val oldAnalysis = analysis
        if (oldProvider != null && oldAnalysis != null) {
            try {
                runOnMainAndWait { oldProvider.unbind(oldAnalysis) }
            } catch (error: Exception) {
                Log.w(TAG, "Error unbinding CameraX", error)
            }
        }
        analysis = null
        camera = null
        provider = null
        if (observerStarted.compareAndSet(true, false)) {
            frameObserver.onCapturerStopped()
        }
        analysisExecutor.shutdown()
        analysisExecutor.awaitTermination(2, TimeUnit.SECONDS)
    }

    private fun <T> runOnMainAndWait(block: () -> T): T {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        val result = java.util.concurrent.atomic.AtomicReference<T>()
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val latch = java.util.concurrent.CountDownLatch(1)
        ContextCompat.getMainExecutor(context).execute {
            try { result.set(block()) } catch (error: Throwable) { failure.set(error) }
            finally { latch.countDown() }
        }
        if (!latch.await(10, TimeUnit.SECONDS)) throw IllegalStateException("Timed out waiting for main thread")
        failure.get()?.let { throw it }
        return result.get()
    }
}
