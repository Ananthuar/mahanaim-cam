package com.mahanaim.cam.camera

import android.hardware.camera2.CameraMetadata

/**
 * Stream quality presets.
 *
 * Bitrates are tuned for a local Wi-Fi / hotspot link, where bandwidth is
 * plentiful. Low bitrates were the main reason the image looked soft and
 * blocky: WebRTC defaults to a ~300 kbps start bitrate and then reduces the
 * resolution when it thinks the encoder is struggling.
 */
enum class StreamQuality(
    val id: String,
    val label: String,
    val width: Int,
    val height: Int,
    /** Max bitrate at 30 FPS, in kbps. Scaled for other frame rates. */
    val baseBitrateKbps: Int
) {
    SD_480("480p", "480p", 854, 480, 2_500),
    HD_720("720p", "720p", 1280, 720, 6_000),
    FHD_1080("1080p", "1080p", 1920, 1080, 12_000);

    fun maxBitrateKbps(fps: Int): Int = when {
        fps >= 50 -> (baseBitrateKbps * 1.6).toInt()
        fps <= 24 -> (baseBitrateKbps * 0.85).toInt()
        else -> baseBitrateKbps
    }

    /** Bitrate the encoder starts at (avoids the blurry first seconds). */
    fun startBitrateKbps(fps: Int): Int = (maxBitrateKbps(fps) * 0.6).toInt()

    /** Floor the bandwidth estimator should not go below on a healthy LAN. */
    fun minBitrateKbps(fps: Int): Int = (maxBitrateKbps(fps) * 0.3).toInt()

    companion object {
        fun fromId(id: String?): StreamQuality? = entries.firstOrNull { it.id == id }
    }
}

enum class WhiteBalance(val id: String, val label: String, val awbMode: Int) {
    AUTO("auto", "Auto", CameraMetadata.CONTROL_AWB_MODE_AUTO),
    INCANDESCENT("incandescent", "Tungsten", CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("fluorescent", "Fluorescent", CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT),
    DAYLIGHT("daylight", "Daylight", CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("cloudy", "Cloudy", CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT);

    companion object {
        fun fromId(id: String?): WhiteBalance? = entries.firstOrNull { it.id == id }
    }
}

enum class OrientationLock(val id: String, val label: String) {
    AUTO("auto", "Auto"),
    LANDSCAPE("landscape", "Landscape"),
    PORTRAIT("portrait", "Portrait");

    companion object {
        fun fromId(id: String?): OrientationLock? = entries.firstOrNull { it.id == id }
    }
}

/** Everything the UI (phone and desktop) needs to know about the camera. */
data class CameraUiState(
    val ready: Boolean = false,
    val frontCamera: Boolean = false,
    val hasFrontCamera: Boolean = true,

    val zoom: Float = 1f,
    val minZoom: Float = 1f,
    val maxZoom: Float = 1f,

    val torch: Boolean = false,
    val hasFlash: Boolean = false,

    val exposureIndex: Int = 0,
    val exposureMin: Int = 0,
    val exposureMax: Int = 0,
    val exposureStep: Float = 0f,

    val whiteBalance: WhiteBalance = WhiteBalance.AUTO,
    val supportedWhiteBalance: List<WhiteBalance> = listOf(WhiteBalance.AUTO),

    val quality: StreamQuality = StreamQuality.HD_720,
    val fps: Int = 30,
    val supportedFps: List<Int> = listOf(30),
    val captureWidth: Int = 0,
    val captureHeight: Int = 0,

    val stabilization: Boolean = false,
    val stabilizationSupported: Boolean = false,
    val lowLight: Boolean = false,

    val orientationLock: OrientationLock = OrientationLock.AUTO,
    val frameRotation: Int = 0,

    val aeLock: Boolean = false,
    val awbLock: Boolean = false,
    val focusLocked: Boolean = false
)

/** Persisted user preferences that survive between sessions. */
data class CameraPreferences(
    val frontCamera: Boolean = false,
    val quality: StreamQuality = StreamQuality.HD_720,
    val fps: Int = 30,
    val whiteBalance: WhiteBalance = WhiteBalance.AUTO,
    val stabilization: Boolean = true,
    val lowLight: Boolean = false,
    val orientationLock: OrientationLock = OrientationLock.AUTO
)

/** Live encoder statistics measured on the phone. */
data class StreamStats(
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double = 0.0,
    val bitrateKbps: Int = 0,
    val codec: String = "",
    val encoder: String = "",
    val qualityLimitation: String = "none",
    val connected: Boolean = false
)

/** Phone health information shown on both phone and desktop. */
data class DeviceStatus(
    val batteryPercent: Int = -1,
    val charging: Boolean = false,
    val temperatureC: Float = 0f,
    val thermalStatus: Int = 0
) {
    val thermalLabel: String
        get() = when (thermalStatus) {
            0 -> "Normal"
            1 -> "Light"
            2 -> "Moderate"
            3 -> "Severe"
            4 -> "Critical"
            5 -> "Emergency"
            6 -> "Shutdown"
            else -> "Unknown"
        }
}

/** Tally state pushed by the desktop operator. */
data class TallyState(
    val onAir: Boolean = false,
    val recording: Boolean = false
)
