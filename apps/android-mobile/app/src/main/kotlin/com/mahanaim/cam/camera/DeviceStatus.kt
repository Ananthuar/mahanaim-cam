package com.mahanaim.cam.camera

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

/** Persists the operator's camera choices between services. */
class CameraPreferencesStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("mahanaim_cam_camera", Context.MODE_PRIVATE)

    fun load(): CameraPreferences = CameraPreferences(
        frontCamera = prefs.getBoolean("front", false),
        quality = StreamQuality.fromId(prefs.getString("quality", null)) ?: StreamQuality.HD_720,
        fps = prefs.getInt("fps", 30),
        whiteBalance = WhiteBalance.fromId(prefs.getString("wb", null)) ?: WhiteBalance.AUTO,
        stabilization = prefs.getBoolean("stabilization", true),
        lowLight = prefs.getBoolean("lowLight", false),
        orientationLock = OrientationLock.fromId(prefs.getString("orientation", null)) ?: OrientationLock.AUTO
    )

    fun save(state: CameraUiState) {
        if (!state.ready) return
        prefs.edit()
            .putBoolean("front", state.frontCamera)
            .putString("quality", state.quality.id)
            .putInt("fps", state.fps)
            .putString("wb", state.whiteBalance.id)
            .putBoolean("stabilization", state.stabilization)
            .putBoolean("lowLight", state.lowLight)
            .putString("orientation", state.orientationLock.id)
            .apply()
    }
}

/** Reads battery and thermal information. */
class DeviceStatusReader(context: Context) {

    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    fun read(): DeviceStatus {
        val battery = try {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }

        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val temperature = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0

        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            powerManager?.currentThermalStatus ?: 0
        } else {
            0
        }

        return DeviceStatus(
            batteryPercent = if (level >= 0 && scale > 0) (level * 100 / scale) else -1,
            charging = plugged != 0,
            temperatureC = temperature / 10f,
            thermalStatus = thermal
        )
    }
}
