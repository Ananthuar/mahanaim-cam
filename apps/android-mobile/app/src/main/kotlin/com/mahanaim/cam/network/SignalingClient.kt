package com.mahanaim.cam.network

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val TAG = "MahanaimCAM/Signaling"
private const val PREFS_NAME = "mahanaim_cam"
private const val KEY_DEVICE_UUID = "device_uuid"
private const val KEY_LAST_URL = "last_desktop_url"
private const val HEARTBEAT_INTERVAL_MS = 10_000L
private const val RECONNECT_DELAY_MS = 3_000L

// --------------------------------------------------
// SIGNALING STATES
// --------------------------------------------------

sealed class SignalingState {
    object Disconnected : SignalingState()
    object Connecting : SignalingState()
    object AwaitingApproval : SignalingState()
    data class Paired(val sessionId: String) : SignalingState()
    data class Rejected(val reason: String) : SignalingState()
    data class Failed(val reason: String) : SignalingState()
}

// --------------------------------------------------
// SIGNALING CLIENT
// --------------------------------------------------

class SignalingClient(
    context: Context,
    private val onMessageReceived: (JSONObject) -> Unit = {},
    private val onStateChanged: (SignalingState) -> Unit
) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    @Volatile private var webSocket: WebSocket? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var currentUrl: String? = null
    @Volatile private var userDisconnected = false
    @Volatile var autoReconnect: Boolean = true

    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            val socket = webSocket ?: return
            val heartbeat = JSONObject().apply {
                put("type", "HEARTBEAT")
                put("timestamp", System.currentTimeMillis())
            }
            if (socket.send(heartbeat.toString())) {
                mainHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    private val reconnectRunnable = Runnable {
        val url = currentUrl
        if (!userDisconnected && autoReconnect && !url.isNullOrBlank() && webSocket == null) {
            Log.d(TAG, "Auto-reconnecting to $url")
            connect(url)
        }
    }

    // --------------------------------------------------
    // PERSISTENCE
    // --------------------------------------------------

    private fun prefs() = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun getDeviceUuid(): String {
        val preferences = prefs()
        val existing = preferences.getString(KEY_DEVICE_UUID, null)
        if (existing != null) return existing

        val newUuid = UUID.randomUUID().toString()
        preferences.edit().putString(KEY_DEVICE_UUID, newUuid).apply()
        return newUuid
    }

    fun getLastDesktopUrl(): String? = prefs().getString(KEY_LAST_URL, null)

    private fun saveLastDesktopUrl(url: String) {
        prefs().edit().putString(KEY_LAST_URL, url).apply()
    }

    // --------------------------------------------------
    // CONNECT
    // --------------------------------------------------

    @Synchronized
    fun connect(rawUrl: String) {
        val url = normalizeUrl(rawUrl)
        if (url == null) {
            onStateChanged(SignalingState.Failed("Invalid desktop connection address."))
            return
        }

        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(heartbeatRunnable)

        closeCurrentSocket("Reconnecting")
        userDisconnected = false
        currentUrl = url
        saveLastDesktopUrl(url)

        onStateChanged(SignalingState.Connecting)

        val request = try {
            Request.Builder().url(url).build()
        } catch (exception: Exception) {
            onStateChanged(SignalingState.Failed(exception.message ?: "Invalid connection address."))
            return
        }

        val socket = client.newWebSocket(request, createListener())
        webSocket = socket
    }

    /** Re-establishes the signaling + WebRTC session using the current URL. */
    fun reconnect() {
        val url = currentUrl ?: getLastDesktopUrl() ?: return
        connect(url)
    }

    private fun normalizeUrl(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.length > 256) return null
        val withScheme = when {
            trimmed.startsWith("ws://") -> trimmed
            trimmed.startsWith("wss://") -> trimmed
            trimmed.contains("://") -> return null
            trimmed.contains(":") -> "ws://$trimmed"
            else -> "ws://$trimmed:8765"
        }
        return if (withScheme.length <= 256) withScheme else null
    }

    private fun createListener(): WebSocketListener = object : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (this@SignalingClient.webSocket !== webSocket) {
                webSocket.close(1000, "Obsolete connection")
                return
            }

            Log.d(TAG, "WebSocket connected")
            onStateChanged(SignalingState.AwaitingApproval)

            val pairingRequest = JSONObject().apply {
                put("type", "PAIR_REQUEST")
                put("deviceName", Build.MODEL ?: "Android Device")
                put("uuid", getDeviceUuid())
                put("platformVersion", Build.VERSION.SDK_INT.toString())
            }

            if (!webSocket.send(pairingRequest.toString())) {
                onStateChanged(SignalingState.Failed("Unable to send pairing request."))
            } else {
                mainHandler.removeCallbacks(heartbeatRunnable)
                mainHandler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL_MS)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (this@SignalingClient.webSocket !== webSocket) return

            try {
                val message = JSONObject(text)
                when (message.optString("type")) {
                    "PAIR_ACCEPT" -> {
                        val receivedSessionId = message.optString("sessionId")
                        if (receivedSessionId.isNotBlank()) {
                            sessionId = receivedSessionId
                            Log.d(TAG, "Pairing accepted: $receivedSessionId")
                            onStateChanged(SignalingState.Paired(receivedSessionId))
                        } else {
                            onStateChanged(SignalingState.Failed("Desktop returned an invalid session."))
                        }
                    }

                    "PAIR_REJECT" -> {
                        val reason = message.optString("reason", "Pairing rejected by desktop.")
                        userDisconnected = true
                        onStateChanged(SignalingState.Rejected(reason))
                    }

                    "HEARTBEAT_ACK" -> Unit

                    "ERROR" -> {
                        onStateChanged(
                            SignalingState.Failed(
                                message.optString("message", "Desktop reported an error.")
                            )
                        )
                    }

                    "SDP_OFFER",
                    "ICE_CANDIDATE",
                    "SESSION_END" -> {
                        val receivedSessionId = message.optString("sessionId")
                        if (receivedSessionId.isBlank() || receivedSessionId != sessionId) {
                            Log.w(TAG, "Ignored message for invalid session")
                            return
                        }
                        onMessageReceived(message)
                    }

                    else -> Log.d(TAG, "Unhandled server message: ${message.optString("type")}")
                }
            } catch (exception: Exception) {
                Log.e(TAG, "Invalid server message", exception)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (this@SignalingClient.webSocket !== webSocket) return

            Log.e(TAG, "WebSocket connection failed", t)
            mainHandler.removeCallbacks(heartbeatRunnable)
            this@SignalingClient.webSocket = null
            sessionId = null

            onStateChanged(SignalingState.Failed(t.message ?: "Unable to connect to desktop."))
            scheduleReconnectIfNeeded()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (this@SignalingClient.webSocket !== webSocket) return

            Log.d(TAG, "WebSocket closed: $reason")
            mainHandler.removeCallbacks(heartbeatRunnable)
            this@SignalingClient.webSocket = null
            sessionId = null

            onStateChanged(SignalingState.Disconnected)
            scheduleReconnectIfNeeded()
        }
    }

    private fun scheduleReconnectIfNeeded() {
        if (userDisconnected || !autoReconnect || currentUrl.isNullOrBlank()) return
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.postDelayed(reconnectRunnable, RECONNECT_DELAY_MS)
    }

    // --------------------------------------------------
    // SEND SIGNALING MESSAGE
    // --------------------------------------------------

    fun sendSignalingMessage(
        type: String,
        payload: JSONObject = JSONObject()
    ): Boolean {
        val socket = webSocket ?: return false
        val activeSessionId = sessionId ?: return false

        val allowedTypes = setOf("SDP_ANSWER", "ICE_CANDIDATE", "SESSION_END")
        if (type !in allowedTypes) {
            Log.w(TAG, "Unsupported outgoing message type: $type")
            return false
        }

        val message = JSONObject(payload.toString()).apply {
            put("type", type)
            put("sessionId", activeSessionId)
        }

        if (socket !== webSocket || !socket.send(message.toString())) {
            Log.e(TAG, "Failed to send signaling message: $type")
            return false
        }

        return true
    }

    // --------------------------------------------------
    // DISCONNECT
    // --------------------------------------------------

    @Synchronized
    fun disconnect() {
        userDisconnected = true
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(heartbeatRunnable)
        closeCurrentSocket("Disconnected by user")
        Log.d(TAG, "Disconnected from desktop")
    }

    private fun closeCurrentSocket(reason: String) {
        val socket = webSocket
        webSocket = null
        sessionId = null
        socket?.close(1000, reason)
    }

    fun getSessionId(): String? = sessionId
}
