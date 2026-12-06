package com.mahanaim.cam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import org.webrtc.CapturerObserver
import org.webrtc.EglBase
import org.webrtc.SurfaceTextureHelper
import org.webrtc.TextureBufferImpl
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import java.util.concurrent.TimeUnit

private const val TAG = "MahanaimCAM/Camera"

/**
 * Zero-copy CameraX → WebRTC capturer.
 *
 * The previous implementation used `ImageAnalysis` and copied every YUV pixel
 * one by one in Kotlin (≈1.4 million ByteBuffer calls per 720p frame). That
 * starved the encoder, dropped frames and made WebRTC lower the resolution –
 * the "bad video quality" symptom.
 *
 * This version renders the CameraX `Preview` stream straight into a WebRTC
 * `SurfaceTextureHelper`. Frames stay on the GPU as OES textures and are fed
 * directly to the hardware encoder, exactly like WebRTC's own Camera2Capturer –
 * while still giving us CameraX's zoom, torch, focus and exposure controls.
 *
 * All camera operations run on the main thread.
 */
@SuppressLint("UnsafeOptInUsageError")
@androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
class CameraXWebRtcCapturer(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    eglContext: EglBase.Context,
    private val videoSource: VideoSource,
    initialPreferences: CameraPreferences,
    private val onStateChanged: (CameraUiState) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)

    private val capturerObserver: CapturerObserver = videoSource.capturerObserver
    private val surfaceTextureHelper: SurfaceTextureHelper =
        SurfaceTextureHelper.create("MahanaimCameraThread", eglContext)

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null

    // Surface hand-over between camera re-binds (only one producer may be
    // connected to the SurfaceTexture at a time).
    private var activeSurface: Surface? = null
    private var pendingRequest: SurfaceRequest? = null

    @Volatile private var stopped = false
    @Volatile private var started = false

    // Values read from the camera thread for every frame.
    @Volatile private var frameFront = false
    @Volatile private var sensorOrientation = 90
    @Volatile private var physicalRotation = 0
    @Volatile private var lastFrameRotation = 0

    @Volatile private var state = CameraUiState(
        frontCamera = initialPreferences.frontCamera,
        quality = initialPreferences.quality,
        fps = initialPreferences.fps,
        whiteBalance = initialPreferences.whiteBalance,
        stabilization = initialPreferences.stabilization,
        lowLight = initialPreferences.lowLight,
        orientationLock = initialPreferences.orientationLock
    )

    private var availableFpsRanges: List<Range<Int>> = emptyList()

    private val orientationListener = object : OrientationEventListener(appContext) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) return
            // Hysteresis: only switch when the phone is clearly in a new
            // position, so a slightly tilted tripod does not flip the stream.
            val candidate = when (orientation) {
                in 60..120 -> 270
                in 150..210 -> 180
                in 240..300 -> 90
                in 0..30, in 330..359 -> 0
                else -> return
            }
            if (candidate != physicalRotation) {
                physicalRotation = candidate
                mainHandler.post { publish() }
            }
        }
    }

    // --------------------------------------------------
    // START / STOP
    // --------------------------------------------------

    fun start() {
        mainHandler.post {
            if (stopped || started) return@post
            started = true

            surfaceTextureHelper.startListening { frame -> onFrame(frame) }
            capturerObserver.onCapturerStarted(true)

            if (orientationListener.canDetectOrientation()) {
                orientationListener.enable()
            }

            val future = ProcessCameraProvider.getInstance(appContext)
            future.addListener({
                if (stopped) return@addListener
                try {
                    provider = future.get(10, TimeUnit.SECONDS)
                    bindCamera()
                } catch (error: Exception) {
                    Log.e(TAG, "CameraX provider unavailable", error)
                    onStatus("Camera unavailable: ${error.localizedMessage ?: "unknown error"}")
                }
            }, mainExecutor)
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true

        val shutdown = Runnable {
            orientationListener.disable()
            try {
                provider?.unbindAll()
            } catch (error: Exception) {
                Log.w(TAG, "Unbind failed", error)
            }
            camera?.cameraInfo?.zoomState?.removeObservers(lifecycleOwner)
            camera = null
            preview = null
            provider = null
            pendingRequest?.willNotProvideSurface()
            pendingRequest = null

            surfaceTextureHelper.stopListening()
            if (started) capturerObserver.onCapturerStopped()
            surfaceTextureHelper.dispose()
            activeSurface?.release()
            activeSurface = null
        }

        if (Looper.myLooper() == Looper.getMainLooper()) shutdown.run() else mainHandler.post(shutdown)
    }

    // --------------------------------------------------
    // FRAME PIPELINE (camera thread)
    // --------------------------------------------------

    private fun onFrame(frame: VideoFrame) {
        if (stopped) return

        val buffer = frame.buffer
        val rotation = computeFrameRotation()
        lastFrameRotation = rotation

        if (buffer is TextureBufferImpl) {
            // The SurfaceTexture transform already contains the sensor rotation
            // and (for the front camera) a mirror. Undo both – rotation is sent
            // as metadata instead, just like WebRTC's Camera2Session.
            val matrix = Matrix().apply {
                preTranslate(0.5f, 0.5f)
                if (frameFront) preScale(-1f, 1f)
                preRotate(-sensorOrientation.toFloat())
                preTranslate(-0.5f, -0.5f)
            }
            val corrected = buffer.applyTransformMatrix(matrix, buffer.width, buffer.height)
            val output = VideoFrame(corrected, rotation, frame.timestampNs)
            capturerObserver.onFrameCaptured(output)
            output.release()
        } else {
            capturerObserver.onFrameCaptured(VideoFrame(buffer, rotation, frame.timestampNs))
        }
    }

    private fun computeFrameRotation(): Int {
        val deviceRotation = when (state.orientationLock) {
            OrientationLock.AUTO -> physicalRotation
            OrientationLock.LANDSCAPE -> if (physicalRotation == 270) 270 else 90
            OrientationLock.PORTRAIT -> if (physicalRotation == 180) 180 else 0
        }
        val adjusted = if (frameFront) deviceRotation else 360 - deviceRotation
        return (sensorOrientation + adjusted) % 360
    }

    // --------------------------------------------------
    // CAMERA BINDING (main thread)
    // --------------------------------------------------

    private fun bindCamera() {
        if (stopped) return
        val cameraProvider = provider ?: return

        val front = state.frontCamera
        var selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

        val hasFront = safeHasCamera(cameraProvider, CameraSelector.DEFAULT_FRONT_CAMERA)
        val hasBack = safeHasCamera(cameraProvider, CameraSelector.DEFAULT_BACK_CAMERA)

        if (!safeHasCamera(cameraProvider, selector)) {
            selector = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            state = state.copy(frontCamera = !front)
            if (!safeHasCamera(cameraProvider, selector)) {
                onStatus("No camera available")
                return
            }
        }

        val cameraInfo = selector.filter(cameraProvider.availableCameraInfos).firstOrNull()
        readCharacteristics(cameraInfo)

        val quality = state.quality
        val resolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(quality.width, quality.height),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        val newPreview = Preview.Builder()
            .setResolutionSelector(resolutionSelector)
            .build()

        newPreview.setSurfaceProvider(mainExecutor) { request -> onSurfaceRequested(request) }

        try {
            camera?.cameraInfo?.zoomState?.removeObservers(lifecycleOwner)
            camera?.cameraInfo?.torchState?.removeObservers(lifecycleOwner)
            cameraProvider.unbindAll()

            val boundCamera = cameraProvider.bindToLifecycle(lifecycleOwner, selector, newPreview)
            camera = boundCamera
            preview = newPreview

            frameFront = state.frontCamera

            boundCamera.cameraInfo.zoomState.observe(lifecycleOwner) { zoom ->
                if (zoom != null) {
                    state = state.copy(
                        zoom = zoom.zoomRatio,
                        minZoom = zoom.minZoomRatio,
                        maxZoom = zoom.maxZoomRatio.coerceAtLeast(1f)
                    )
                    publish()
                }
            }
            boundCamera.cameraInfo.torchState.observe(lifecycleOwner) { torch ->
                state = state.copy(torch = torch == 1)
                publish()
            }

            val exposure = boundCamera.cameraInfo.exposureState
            state = state.copy(
                ready = true,
                hasFrontCamera = hasFront && hasBack,
                hasFlash = boundCamera.cameraInfo.hasFlashUnit(),
                torch = false,
                exposureIndex = 0,
                exposureMin = if (exposure.isExposureCompensationSupported) exposure.exposureCompensationRange.lower else 0,
                exposureMax = if (exposure.isExposureCompensationSupported) exposure.exposureCompensationRange.upper else 0,
                exposureStep = exposure.exposureCompensationStep.toFloat(),
                aeLock = false,
                awbLock = false,
                focusLocked = false
            )

            applyCaptureOptions()
            publish()

            onStatus(if (state.frontCamera) "Front camera live" else "Rear camera live")
            Log.d(TAG, "Camera bound: front=${state.frontCamera} quality=${quality.id} fps=${state.fps}")
        } catch (error: Exception) {
            Log.e(TAG, "Unable to bind camera", error)
            state = state.copy(ready = false)
            publish()
            onStatus("Unable to start camera: ${error.localizedMessage ?: "unknown error"}")
        }
    }

    private fun safeHasCamera(provider: ProcessCameraProvider, selector: CameraSelector): Boolean =
        try {
            provider.hasCamera(selector)
        } catch (_: Exception) {
            false
        }

    private fun readCharacteristics(info: CameraInfo?) {
        if (info == null) return
        val camera2 = Camera2CameraInfo.from(info)

        sensorOrientation = camera2.getCameraCharacteristic(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val ranges = camera2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { range ->
                // Some legacy HALs report ranges multiplied by 1000.
                if (range.upper > 1000) Range(range.lower / 1000, range.upper / 1000) else range
            } ?: emptyList()
        availableFpsRanges = ranges

        val supportedFps = listOf(24, 30, 60).filter { fps -> ranges.any { it.upper == fps } }
            .ifEmpty { listOf(30) }

        val awbModes = camera2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
            ?.toSet() ?: setOf(CameraMetadata.CONTROL_AWB_MODE_AUTO)
        val supportedWb = WhiteBalance.entries.filter { it.awbMode in awbModes }
            .ifEmpty { listOf(WhiteBalance.AUTO) }

        val stabilizationModes = camera2.getCameraCharacteristic(
            CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES
        )?.toSet() ?: emptySet()
        val stabilizationSupported = CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in stabilizationModes

        val fps = if (state.fps in supportedFps) state.fps else supportedFps.firstOrNull { it == 30 } ?: supportedFps.first()

        state = state.copy(
            fps = fps,
            supportedFps = supportedFps,
            supportedWhiteBalance = supportedWb,
            whiteBalance = if (state.whiteBalance in supportedWb) state.whiteBalance else WhiteBalance.AUTO,
            stabilizationSupported = stabilizationSupported
        )
    }

    private fun chooseFpsRange(fps: Int, lowLight: Boolean): Range<Int>? {
        val candidates = availableFpsRanges.filter { it.upper == fps }
        if (candidates.isEmpty()) return null
        return if (lowLight) {
            // Variable frame rate lets the sensor expose longer in dim churches.
            candidates.minByOrNull { it.lower }
        } else {
            // Fixed frame rate = smoothest motion for the encoder.
            candidates.maxByOrNull { it.lower }
        }
    }

    private fun applyCaptureOptions() {
        val activeCamera = camera ?: return
        val builder = CaptureRequestOptions.Builder()

        chooseFpsRange(state.fps, state.lowLight)?.let {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
        }
        builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, state.whiteBalance.awbMode)
        if (state.stabilizationSupported) {
            builder.setCaptureRequestOption(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                if (state.stabilization) CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
                else CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
        }
        builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, state.aeLock)
        builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, state.awbLock)

        try {
            Camera2CameraControl.from(activeCamera.cameraControl).setCaptureRequestOptions(builder.build())
        } catch (error: Exception) {
            Log.w(TAG, "Unable to apply capture options", error)
        }
    }

    // --------------------------------------------------
    // SURFACE HAND-OVER
    // --------------------------------------------------

    private fun onSurfaceRequested(request: SurfaceRequest) {
        if (stopped) {
            request.willNotProvideSurface()
            return
        }
        if (activeSurface != null) {
            // Wait until the previous camera session releases the surface.
            pendingRequest?.willNotProvideSurface()
            pendingRequest = request
            return
        }
        provideSurface(request)
    }

    private fun provideSurface(request: SurfaceRequest) {
        val resolution = request.resolution
        val surfaceTexture = surfaceTextureHelper.surfaceTexture
        surfaceTexture.setDefaultBufferSize(resolution.width, resolution.height)
        surfaceTextureHelper.setTextureSize(resolution.width, resolution.height)

        val surface = Surface(surfaceTexture)
        activeSurface = surface

        state = state.copy(captureWidth = resolution.width, captureHeight = resolution.height)
        publish()
        Log.d(TAG, "Camera surface ${resolution.width}x${resolution.height}")

        request.provideSurface(surface, mainExecutor) {
            surface.release()
            if (activeSurface === surface) activeSurface = null
            val next = pendingRequest
            pendingRequest = null
            if (next != null && !stopped) provideSurface(next)
        }
    }

    // --------------------------------------------------
    // CONTROLS (thread-safe; executed on main thread)
    // --------------------------------------------------

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun switchCamera() = onMain {
        if (stopped) return@onMain
        state = state.copy(frontCamera = !state.frontCamera, zoom = 1f, torch = false)
        bindCamera()
    }

    fun setQuality(quality: StreamQuality) = onMain {
        if (stopped || quality == state.quality) return@onMain
        state = state.copy(quality = quality)
        bindCamera()
    }

    fun setFps(fps: Int) = onMain {
        if (stopped || fps == state.fps || fps !in state.supportedFps) return@onMain
        state = state.copy(fps = fps)
        applyCaptureOptions()
        publish()
    }

    fun setZoom(ratio: Float) = onMain {
        val active = camera ?: return@onMain
        val clamped = ratio.coerceIn(state.minZoom, state.maxZoom)
        active.cameraControl.setZoomRatio(clamped)
        state = state.copy(zoom = clamped)
        publish()
    }

    fun setTorch(enabled: Boolean) = onMain {
        val active = camera ?: return@onMain
        if (!state.hasFlash) {
            onStatus("This camera has no flash")
            return@onMain
        }
        active.cameraControl.enableTorch(enabled)
        state = state.copy(torch = enabled)
        publish()
    }

    fun setExposure(index: Int) = onMain {
        val active = camera ?: return@onMain
        if (state.exposureMin == state.exposureMax) return@onMain
        val clamped = index.coerceIn(state.exposureMin, state.exposureMax)
        active.cameraControl.setExposureCompensationIndex(clamped)
        state = state.copy(exposureIndex = clamped)
        publish()
    }

    fun setWhiteBalance(mode: WhiteBalance) = onMain {
        if (mode !in state.supportedWhiteBalance) return@onMain
        state = state.copy(whiteBalance = mode, awbLock = false)
        applyCaptureOptions()
        publish()
    }

    fun setStabilization(enabled: Boolean) = onMain {
        if (!state.stabilizationSupported) return@onMain
        state = state.copy(stabilization = enabled)
        applyCaptureOptions()
        publish()
    }

    fun setLowLight(enabled: Boolean) = onMain {
        state = state.copy(lowLight = enabled)
        applyCaptureOptions()
        publish()
    }

    fun setAeLock(enabled: Boolean) = onMain {
        state = state.copy(aeLock = enabled)
        applyCaptureOptions()
        publish()
    }

    fun setAwbLock(enabled: Boolean) = onMain {
        state = state.copy(awbLock = enabled)
        applyCaptureOptions()
        publish()
    }

    fun setOrientationLock(lock: OrientationLock) = onMain {
        state = state.copy(orientationLock = lock)
        publish()
    }

    /**
     * Focus and meter on a point of the *streamed* picture.
     * [x] and [y] are 0..1, relative to the upright (rotated), un-mirrored frame.
     */
    fun focusAt(x: Float, y: Float) = onMain {
        val active = camera ?: return@onMain
        val nx = x.coerceIn(0f, 1f)
        val ny = y.coerceIn(0f, 1f)

        // Undo the frame rotation to get sensor-buffer coordinates.
        val (u, v) = when (lastFrameRotation) {
            90 -> ny to 1f - nx
            180 -> 1f - nx to 1f - ny
            270 -> 1f - ny to nx
            else -> nx to ny
        }

        try {
            val point = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(u, v, 0.12f)
            val action = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            ).disableAutoCancel().build()
            active.cameraControl.startFocusAndMetering(action)
            state = state.copy(focusLocked = true)
            publish()
        } catch (error: Exception) {
            Log.w(TAG, "Focus request failed", error)
        }
    }

    fun resetFocus() = onMain {
        camera?.cameraControl?.cancelFocusAndMetering()
        state = state.copy(focusLocked = false)
        publish()
    }

    fun currentState(): CameraUiState = state.copy(frameRotation = lastFrameRotation)

    private fun publish() {
        onStateChanged(state.copy(frameRotation = computeFrameRotation()))
    }
}
