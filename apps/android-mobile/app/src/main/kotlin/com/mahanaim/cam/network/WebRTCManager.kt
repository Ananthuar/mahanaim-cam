package com.mahanaim.cam.network

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.LifecycleOwner
import com.mahanaim.cam.camera.CameraPreferencesStore
import com.mahanaim.cam.camera.CameraUiState
import com.mahanaim.cam.camera.CameraXWebRtcCapturer
import com.mahanaim.cam.camera.DeviceStatus
import com.mahanaim.cam.camera.DeviceStatusReader
import com.mahanaim.cam.camera.OrientationLock
import com.mahanaim.cam.camera.StreamQuality
import com.mahanaim.cam.camera.StreamStats
import com.mahanaim.cam.camera.TallyState
import com.mahanaim.cam.camera.WhiteBalance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsReport
import org.webrtc.RendererCommon
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

private const val TAG = "MahanaimCAM/WebRTC"

/** Upper bound advertised in SDP; the per-preset cap is applied on the sender. */
private const val SDP_MAX_BITRATE_KBPS = 25_000

class WebRTCManager(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val signalingClient: SignalingClient,
    private val onStatusChanged: (String) -> Unit = {},
    private val onConnectionLost: () -> Unit = {}
) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val preferencesStore = CameraPreferencesStore(appContext)
    private val deviceStatusReader = DeviceStatusReader(appContext)

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var videoSender: RtpSender? = null
    private var controlChannel: DataChannel? = null

    private var capturer: CameraXWebRtcCapturer? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null

    private var localPreviewRenderer: SurfaceViewRenderer? = null

    private var remoteDescriptionSet = false
    private val pendingIceCandidates = mutableListOf<IceCandidate>()

    @Volatile private var disposed = false

    private var lastBytesSent = 0.0
    private var lastStatsTimestampUs = 0.0
    private var stateSendScheduled = false

    // Applied output format, to avoid redundant updates.
    private var appliedQuality: StreamQuality? = null
    private var appliedFps = 0

    private val _cameraState = MutableStateFlow(CameraUiState())
    val cameraState: StateFlow<CameraUiState> = _cameraState.asStateFlow()

    private val _streamStats = MutableStateFlow(StreamStats())
    val streamStats: StateFlow<StreamStats> = _streamStats.asStateFlow()

    private val _deviceStatus = MutableStateFlow(DeviceStatus())
    val deviceStatus: StateFlow<DeviceStatus> = _deviceStatus.asStateFlow()

    private val _tally = MutableStateFlow(TallyState())
    val tally: StateFlow<TallyState> = _tally.asStateFlow()

    val isFrontCamera: Boolean get() = _cameraState.value.frontCamera

    // --------------------------------------------------
    // INITIALIZE WEBRTC
    // --------------------------------------------------

    @Synchronized
    fun initialize(): Boolean {
        if (factory != null) return true
        if (disposed) return false

        return try {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions
                    .builder(appContext)
                    .createInitializationOptions()
            )

            val egl = EglBase.create()
            eglBase = egl

            // Hardware encoders first; H.264 High Profile gives noticeably
            // better detail at the same bitrate on most phones.
            val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
            val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)

            factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(encoderFactory)
                .setVideoDecoderFactory(decoderFactory)
                .createPeerConnectionFactory()

            Log.d(TAG, "WebRTC initialized")
            true
        } catch (exception: Exception) {
            Log.e(TAG, "WebRTC initialization failed", exception)
            onStatusChanged("WebRTC initialization failed")
            release()
            false
        }
    }

    // --------------------------------------------------
    // LOCAL PREVIEW
    // --------------------------------------------------

    fun attachLocalPreviewRenderer(renderer: SurfaceViewRenderer): Boolean {
        if (disposed || !initialize()) return false

        return try {
            val eglContext = eglBase?.eglBaseContext ?: return false
            if (localPreviewRenderer === renderer) return true

            detachLocalPreviewRenderer()

            renderer.init(eglContext, null)
            renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            renderer.setEnableHardwareScaler(true)
            renderer.setMirror(isFrontCamera)

            localPreviewRenderer = renderer
            videoTrack?.addSink(renderer)
            true
        } catch (exception: Exception) {
            Log.e(TAG, "Unable to attach local preview renderer", exception)
            false
        }
    }

    fun detachLocalPreviewRenderer() {
        val renderer = localPreviewRenderer ?: return
        try {
            videoTrack?.removeSink(renderer)
            renderer.release()
        } catch (exception: Exception) {
            Log.w(TAG, "Error detaching local preview renderer", exception)
        } finally {
            localPreviewRenderer = null
        }
    }

    // --------------------------------------------------
    // CAMERA CONTROLS
    // --------------------------------------------------

    fun switchCamera(): Boolean {
        val active = capturer ?: return false
        if (!_cameraState.value.hasFrontCamera) return false
        active.switchCamera()
        return true
    }

    fun setQuality(quality: StreamQuality) { capturer?.setQuality(quality) }
    fun setFps(fps: Int) { capturer?.setFps(fps) }
    fun setZoomRatio(ratio: Float) { capturer?.setZoom(ratio) }
    fun setTorch(enabled: Boolean) { capturer?.setTorch(enabled) }
    fun setExposure(index: Int) { capturer?.setExposure(index) }
    fun setWhiteBalance(mode: WhiteBalance) { capturer?.setWhiteBalance(mode) }
    fun setStabilization(enabled: Boolean) { capturer?.setStabilization(enabled) }
    fun setLowLight(enabled: Boolean) { capturer?.setLowLight(enabled) }
    fun setAeLock(enabled: Boolean) { capturer?.setAeLock(enabled) }
    fun setAwbLock(enabled: Boolean) { capturer?.setAwbLock(enabled) }
    fun setOrientationLock(lock: OrientationLock) { capturer?.setOrientationLock(lock) }
    fun focusAt(x: Float, y: Float) { capturer?.focusAt(x, y) }
    fun resetFocus() { capturer?.resetFocus() }

    private fun onCameraStateChanged(state: CameraUiState) {
        mainHandler.post {
            if (disposed) return@post
            val previous = _cameraState.value
            _cameraState.value = state
            localPreviewRenderer?.setMirror(state.frontCamera)

            if (state.quality != appliedQuality || state.fps != appliedFps) {
                applyOutputFormat(state.quality, state.fps)
            }
            if (previous.ready != state.ready || previous != state) {
                preferencesStore.save(state)
                scheduleStateSend()
            }
        }
    }

    /** Pins the encoder input to the selected resolution and frame rate. */
    private fun applyOutputFormat(quality: StreamQuality, fps: Int) {
        val source = videoSource ?: return
        source.adaptOutputFormat(quality.width, quality.height, quality.height, quality.width, fps)
        appliedQuality = quality
        appliedFps = fps
        applySenderParameters()
        Log.d(TAG, "Output format ${quality.width}x${quality.height}@$fps")
    }

    // --------------------------------------------------
    // SIGNALING
    // --------------------------------------------------

    fun handleSignalingMessage(message: JSONObject) {
        if (disposed) return

        when (message.optString("type")) {
            "SDP_OFFER" -> {
                val sdp = message.optString("sdp")
                if (sdp.isBlank()) {
                    onStatusChanged("Invalid desktop offer")
                    return
                }
                handleOffer(sdp)
            }
            "ICE_CANDIDATE" -> handleRemoteIceCandidate(message)
            "SESSION_END" -> {
                Log.d(TAG, "Desktop ended the session")
                stop()
            }
        }
    }

    private fun handleOffer(sdp: String) {
        if (disposed || !initialize()) return

        if (peerConnection != null) {
            Log.w(TAG, "Ignoring duplicate SDP offer")
            return
        }

        onStatusChanged("Preparing camera...")
        if (!startCamera()) {
            onStatusChanged("Unable to start camera")
            return
        }

        val peerFactory = factory ?: return

        val configuration = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            // Keep the configured resolution; never let CPU heuristics shrink it.
            enableCpuOveruseDetection = false
        }

        val connection = peerFactory.createPeerConnection(configuration, createPeerConnectionObserver())
        if (connection == null) {
            onStatusChanged("Unable to create video connection")
            return
        }
        peerConnection = connection

        val track = videoTrack ?: run {
            onStatusChanged("Camera video track unavailable")
            return
        }

        videoSender = connection.addTrack(track, listOf("mahanaim-stream"))
        if (videoSender == null) {
            onStatusChanged("Unable to add camera video track")
            return
        }
        applySenderParameters()

        val state = _cameraState.value
        val quality = appliedQuality ?: state.quality
        val fps = if (appliedFps > 0) appliedFps else state.fps
        val tunedOffer = SdpUtils.withBitrateHints(
            sdp,
            startKbps = quality.startBitrateKbps(fps),
            minKbps = quality.minBitrateKbps(fps),
            maxKbps = SDP_MAX_BITRATE_KBPS
        )

        onStatusChanged("Processing desktop offer...")

        connection.setRemoteDescription(object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                if (disposed) return
                remoteDescriptionSet = true
                applyPendingIceCandidates()
                createAnswer(connection)
            }

            override fun onSetFailure(error: String?) {
                Log.e(TAG, "Failed to set remote SDP: $error")
                onStatusChanged("Failed to apply desktop offer")
            }
        }, SessionDescription(SessionDescription.Type.OFFER, tunedOffer))
    }

    private fun createAnswer(connection: PeerConnection) {
        if (disposed) return

        connection.createAnswer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(description: SessionDescription?) {
                if (disposed || description == null) return

                connection.setLocalDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        if (disposed) return
                        applySenderParameters()

                        val payload = JSONObject().apply {
                            put("sdp", connection.localDescription?.description ?: "")
                        }
                        val sent = signalingClient.sendSignalingMessage("SDP_ANSWER", payload)
                        onStatusChanged(if (sent) "Video stream starting..." else "Unable to send SDP answer")
                    }

                    override fun onSetFailure(error: String?) {
                        Log.e(TAG, "Unable to set local SDP: $error")
                        onStatusChanged("Failed to configure video connection")
                    }
                }, description)
            }

            override fun onCreateFailure(error: String?) {
                Log.e(TAG, "Unable to create SDP answer: $error")
                onStatusChanged("Failed to create video response")
            }
        }, MediaConstraints())
    }

    /**
     * Encoder settings that matter most for picture quality:
     *  - maintain-resolution: under pressure, drop frames rather than turning
     *    1080p into a blurry 480p.
     *  - min/max bitrate per preset, high priority on the network.
     */
    private fun applySenderParameters() {
        val sender = videoSender ?: return
        val state = _cameraState.value
        val quality = appliedQuality ?: state.quality
        val fps = if (appliedFps > 0) appliedFps else state.fps

        try {
            val parameters = sender.parameters
            parameters.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
            parameters.encodings.forEach { encoding ->
                encoding.maxBitrateBps = quality.maxBitrateKbps(fps) * 1000
                encoding.minBitrateBps = quality.minBitrateKbps(fps) * 1000
                encoding.maxFramerate = fps
                encoding.scaleResolutionDownBy = 1.0
                encoding.bitratePriority = 4.0
                encoding.networkPriority = 3 // high
            }
            sender.parameters = parameters
        } catch (exception: Exception) {
            Log.w(TAG, "Unable to configure video encoder", exception)
        }
    }

    // --------------------------------------------------
    // CAMERA
    // --------------------------------------------------

    private fun startCamera(): Boolean {
        if (capturer != null) return true
        return try {
            val peerFactory = factory ?: return false
            val eglContext = eglBase?.eglBaseContext ?: return false

            val source = peerFactory.createVideoSource(false)
            videoSource = source
            videoTrack = peerFactory.createVideoTrack("mahanaim-camera-track", source)

            val preferences = preferencesStore.load()
            appliedQuality = null
            applyOutputFormat(preferences.quality, preferences.fps)

            val newCapturer = CameraXWebRtcCapturer(
                context = appContext,
                lifecycleOwner = lifecycleOwner,
                eglContext = eglContext,
                videoSource = source,
                initialPreferences = preferences,
                onStateChanged = ::onCameraStateChanged,
                onStatus = onStatusChanged
            )
            capturer = newCapturer
            newCapturer.start()

            localPreviewRenderer?.let { renderer ->
                videoTrack?.addSink(renderer)
                renderer.setMirror(preferences.frontCamera)
            }

            startMonitoring()
            true
        } catch (exception: Exception) {
            Log.e(TAG, "Camera startup failed", exception)
            false
        }
    }

    // --------------------------------------------------
    // REMOTE CONTROL (DATA CHANNEL)
    // --------------------------------------------------

    private fun attachControlChannel(channel: DataChannel) {
        controlChannel?.let {
            it.unregisterObserver()
            it.dispose()
        }
        controlChannel = channel

        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}

            override fun onStateChange() {
                Log.d(TAG, "Control channel: ${channel.state()}")
                if (channel.state() == DataChannel.State.OPEN) {
                    mainHandler.post { sendState() }
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                if (buffer.binary) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                val text = String(bytes, StandardCharsets.UTF_8)
                mainHandler.post { handleControlMessage(text) }
            }
        })
    }

    private fun handleControlMessage(text: String) {
        if (disposed) return
        val message = try {
            JSONObject(text)
        } catch (_: Exception) {
            Log.w(TAG, "Invalid control message")
            return
        }

        when (message.optString("type")) {
            "tally" -> {
                _tally.value = TallyState(
                    onAir = message.optBoolean("onAir", false),
                    recording = message.optBoolean("recording", false)
                )
                return
            }
            "cmd" -> Unit
            else -> return
        }

        val value = message.opt("value")
        when (message.optString("action")) {
            "requestState" -> sendState()
            "switchCamera" -> switchCamera()
            "setZoom" -> (value as? Number)?.let { setZoomRatio(it.toFloat()) }
            "setTorch" -> (value as? Boolean)?.let { setTorch(it) }
            "setExposure" -> (value as? Number)?.let { setExposure(it.toInt()) }
            "setWhiteBalance" -> WhiteBalance.fromId(value as? String)?.let { setWhiteBalance(it) }
            "setQuality" -> StreamQuality.fromId(value as? String)?.let { setQuality(it) }
            "setFps" -> (value as? Number)?.let { setFps(it.toInt()) }
            "setStabilization" -> (value as? Boolean)?.let { setStabilization(it) }
            "setLowLight" -> (value as? Boolean)?.let { setLowLight(it) }
            "setAeLock" -> (value as? Boolean)?.let { setAeLock(it) }
            "setAwbLock" -> (value as? Boolean)?.let { setAwbLock(it) }
            "setOrientationLock" -> OrientationLock.fromId(value as? String)?.let { setOrientationLock(it) }
            "focusAt" -> (value as? JSONObject)?.let {
                focusAt(it.optDouble("x", 0.5).toFloat(), it.optDouble("y", 0.5).toFloat())
            }
            "resetFocus" -> resetFocus()
            else -> Log.d(TAG, "Unknown control action")
        }
    }

    private fun scheduleStateSend() {
        if (stateSendScheduled) return
        stateSendScheduled = true
        mainHandler.postDelayed({
            stateSendScheduled = false
            sendState()
        }, 120)
    }

    private fun sendState() {
        val channel = controlChannel ?: return
        if (disposed || channel.state() != DataChannel.State.OPEN) return

        val camera = _cameraState.value
        val device = _deviceStatus.value
        val stats = _streamStats.value

        val payload = JSONObject().apply {
            put("type", "state")
            put("camera", JSONObject().apply {
                put("ready", camera.ready)
                put("front", camera.frontCamera)
                put("canSwitch", camera.hasFrontCamera)
                put("zoom", camera.zoom.toDouble())
                put("minZoom", camera.minZoom.toDouble())
                put("maxZoom", camera.maxZoom.toDouble())
                put("torch", camera.torch)
                put("hasFlash", camera.hasFlash)
                put("exposureIndex", camera.exposureIndex)
                put("exposureMin", camera.exposureMin)
                put("exposureMax", camera.exposureMax)
                put("exposureStep", camera.exposureStep.toDouble())
                put("whiteBalance", camera.whiteBalance.id)
                put("supportedWhiteBalance", JSONArray(camera.supportedWhiteBalance.map { it.id }))
                put("quality", camera.quality.id)
                put("fps", camera.fps)
                put("supportedFps", JSONArray(camera.supportedFps))
                put("captureWidth", camera.captureWidth)
                put("captureHeight", camera.captureHeight)
                put("stabilization", camera.stabilization)
                put("stabilizationSupported", camera.stabilizationSupported)
                put("lowLight", camera.lowLight)
                put("orientationLock", camera.orientationLock.id)
                put("aeLock", camera.aeLock)
                put("awbLock", camera.awbLock)
                put("focusLocked", camera.focusLocked)
            })
            put("device", JSONObject().apply {
                put("model", Build.MODEL ?: "Android")
                put("battery", device.batteryPercent)
                put("charging", device.charging)
                put("temperatureC", device.temperatureC.toDouble())
                put("thermal", device.thermalLabel)
            })
            put("stats", JSONObject().apply {
                put("width", stats.width)
                put("height", stats.height)
                put("fps", stats.fps)
                put("bitrateKbps", stats.bitrateKbps)
                put("codec", stats.codec)
                put("encoder", stats.encoder)
                put("qualityLimitation", stats.qualityLimitation)
            })
        }

        try {
            val bytes = payload.toString().toByteArray(StandardCharsets.UTF_8)
            channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
        } catch (exception: Exception) {
            Log.w(TAG, "Unable to send control state", exception)
        }
    }

    // --------------------------------------------------
    // STATS + DEVICE MONITORING
    // --------------------------------------------------

    private fun startMonitoring() {
        scope.launch {
            while (isActive && !disposed) {
                _deviceStatus.value = deviceStatusReader.read()
                peerConnection?.getStats { report -> handleStats(report) }
                delay(1000)
                sendState()
            }
        }
    }

    private fun handleStats(report: RTCStatsReport) {
        var next: StreamStats? = null

        report.statsMap.values.forEach { stat ->
            if (stat.type != "outbound-rtp") return@forEach
            val members = stat.members
            if (members["kind"] != "video") return@forEach

            val bytesSent = (members["bytesSent"] as? Number)?.toDouble() ?: 0.0
            val timestamp = stat.timestampUs
            var bitrate = 0
            if (lastStatsTimestampUs > 0 && timestamp > lastStatsTimestampUs) {
                val seconds = (timestamp - lastStatsTimestampUs) / 1_000_000.0
                bitrate = (((bytesSent - lastBytesSent) * 8 / seconds) / 1000).toInt().coerceAtLeast(0)
            }
            lastBytesSent = bytesSent
            lastStatsTimestampUs = timestamp

            val codecId = members["codecId"] as? String
            val codec = codecId?.let { report.statsMap[it]?.members?.get("mimeType") as? String }
                ?.substringAfter("/") ?: ""

            next = StreamStats(
                width = (members["frameWidth"] as? Number)?.toInt() ?: 0,
                height = (members["frameHeight"] as? Number)?.toInt() ?: 0,
                fps = (members["framesPerSecond"] as? Number)?.toDouble() ?: 0.0,
                bitrateKbps = bitrate,
                codec = codec,
                encoder = members["encoderImplementation"] as? String ?: "",
                qualityLimitation = members["qualityLimitationReason"] as? String ?: "none",
                connected = true
            )
        }

        next?.let { stats -> mainHandler.post { if (!disposed) _streamStats.value = stats } }
    }

    // --------------------------------------------------
    // PEER CONNECTION OBSERVER
    // --------------------------------------------------

    private fun createPeerConnectionObserver(): PeerConnection.Observer = object : PeerConnection.Observer {

        override fun onSignalingChange(state: PeerConnection.SignalingState) {
            Log.d(TAG, "Signaling state: $state")
        }

        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            Log.d(TAG, "ICE connection state: $state")
            when (state) {
                PeerConnection.IceConnectionState.CONNECTED,
                PeerConnection.IceConnectionState.COMPLETED -> onStatusChanged("Live on desktop")
                PeerConnection.IceConnectionState.DISCONNECTED -> onStatusChanged("Video connection interrupted...")
                PeerConnection.IceConnectionState.FAILED -> {
                    onStatusChanged("Video connection failed – reconnecting")
                    mainHandler.post { if (!disposed) onConnectionLost() }
                }
                else -> Unit
            }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}

        override fun onIceCandidate(candidate: IceCandidate) {
            if (disposed) return
            val payload = JSONObject().apply {
                put("candidate", candidate.sdp)
                put("sdpMid", candidate.sdpMid ?: "")
                put("sdpMLineIndex", candidate.sdpMLineIndex)
            }
            if (!signalingClient.sendSignalingMessage("ICE_CANDIDATE", payload)) {
                Log.w(TAG, "Unable to send ICE candidate")
            }
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: org.webrtc.MediaStream) {}
        override fun onRemoveStream(stream: org.webrtc.MediaStream) {}

        override fun onDataChannel(channel: DataChannel) {
            Log.d(TAG, "Data channel received: ${channel.label()}")
            if (channel.label() == "control") {
                mainHandler.post { if (!disposed) attachControlChannel(channel) }
            }
        }

        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: org.webrtc.RtpReceiver, streams: Array<out org.webrtc.MediaStream>) {}
        override fun onTrack(transceiver: org.webrtc.RtpTransceiver) {}
    }

    // --------------------------------------------------
    // ICE
    // --------------------------------------------------

    private fun handleRemoteIceCandidate(message: JSONObject) {
        val candidateText = message.optString("candidate")
        if (candidateText.isBlank()) return

        val candidate = IceCandidate(
            message.optString("sdpMid"),
            message.optInt("sdpMLineIndex"),
            candidateText
        )

        val connection = peerConnection
        if (!remoteDescriptionSet || connection == null) {
            synchronized(pendingIceCandidates) { pendingIceCandidates.add(candidate) }
            return
        }

        if (!connection.addIceCandidate(candidate)) {
            Log.w(TAG, "Unable to add remote ICE candidate")
        }
    }

    private fun applyPendingIceCandidates() {
        val connection = peerConnection ?: return
        val candidates = synchronized(pendingIceCandidates) {
            val copy = pendingIceCandidates.toList()
            pendingIceCandidates.clear()
            copy
        }
        candidates.forEach { connection.addIceCandidate(it) }
    }

    // --------------------------------------------------
    // STOP / RELEASE
    // --------------------------------------------------

    @Synchronized
    fun stop() {
        if (disposed) return
        release()
        onStatusChanged("Video streaming stopped")
    }

    @Synchronized
    fun release() {
        if (disposed && factory == null) return
        disposed = true
        scope.cancel()

        mainHandler.post { detachLocalPreviewRenderer() }

        try {
            capturer?.stop()
        } catch (exception: Exception) {
            Log.w(TAG, "Camera stop error", exception)
        }
        capturer = null

        controlChannel?.let {
            try {
                it.unregisterObserver()
                it.close()
                it.dispose()
            } catch (_: Exception) {
            }
        }
        controlChannel = null

        peerConnection?.close()
        peerConnection?.dispose()
        peerConnection = null
        videoSender = null

        videoTrack?.dispose()
        videoTrack = null

        videoSource?.dispose()
        videoSource = null

        factory?.dispose()
        factory = null

        // Release EGL after the renderer has been detached on the main thread.
        val egl = eglBase
        eglBase = null
        mainHandler.post { egl?.release() }

        remoteDescriptionSet = false
        synchronized(pendingIceCandidates) { pendingIceCandidates.clear() }

        Log.d(TAG, "WebRTC resources released")
    }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }
}
