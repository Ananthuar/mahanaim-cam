package com.mahanaim.cam.ui.screens

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import com.mahanaim.cam.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.mahanaim.cam.camera.CameraUiState
import com.mahanaim.cam.camera.DeviceStatus
import com.mahanaim.cam.camera.OrientationLock
import com.mahanaim.cam.camera.StreamQuality
import com.mahanaim.cam.camera.StreamStats
import com.mahanaim.cam.camera.TallyState
import com.mahanaim.cam.network.SignalingClient
import com.mahanaim.cam.network.SignalingState
import com.mahanaim.cam.network.WebRTCManager
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.webrtc.SurfaceViewRenderer
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

private const val TAG = "MahanaimCAM/Camera"

// --------------------------------------------------
// MAHANAIM CAM DESIGN COLORS
// --------------------------------------------------

private val CamBackground = Color(0xFF0C101B)
private val CamSurface = Color(0xFF171E2D)
private val CamSurfaceLight = Color(0xFF202B3B)
private val CamGold = Color(0xFFD5B66D)
private val CamTeal = Color(0xFF268C91)
private val CamText = Color(0xFFF4F3EF)
private val CamMuted = Color(0xFF9AA7B8)
private val CamGreen = Color(0xFF43D18A)
private val CamRed = Color(0xFFFF5364)
private val CamAmber = Color(0xFFF5A524)

// --------------------------------------------------
// MAIN SCREEN
// --------------------------------------------------

@Composable
fun HomeScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var signalingState by remember { mutableStateOf<SignalingState>(SignalingState.Disconnected) }
    var cameraActive by remember { mutableStateOf(false) }
    var isScanning by remember { mutableStateOf(false) }
    var scanAfterPermission by remember { mutableStateOf(false) }
    var permissionMessage by remember { mutableStateOf<String?>(null) }
    var streamStatus by remember { mutableStateOf("Waiting for desktop connection") }
    var activeManager by remember { mutableStateOf<WebRTCManager?>(null) }

    val webRtcManagerRef = remember { AtomicReference<WebRTCManager?>(null) }
    val messageLock = remember { Any() }
    val pendingMessages = remember { mutableListOf<JSONObject>() }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        if (granted) {
            permissionMessage = null
            if (scanAfterPermission) {
                isScanning = true
                cameraActive = false
                scanAfterPermission = false
            } else {
                cameraActive = true
            }
        } else {
            scanAfterPermission = false
            permissionMessage = "Camera permission is required."
        }
    }

    val signalingClient = remember(context) {
        SignalingClient(
            context = context,
            onMessageReceived = { message ->
                synchronized(messageLock) {
                    val manager = webRtcManagerRef.get()
                    if (manager != null) {
                        manager.handleSignalingMessage(message)
                    } else {
                        pendingMessages.add(message)
                    }
                }
            },
            onStateChanged = { newState ->
                Handler(Looper.getMainLooper()).post {
                    signalingState = newState
                }
            }
        )
    }

    var desktopUrlInput by remember {
        mutableStateOf(signalingClient.getLastDesktopUrl() ?: "")
    }

    // Keep screen awake while paired/streaming so the phone never sleeps mid-service.
    val isPaired = signalingState is SignalingState.Paired
    DisposableEffect(isPaired) {
        val window = (context as? Activity)?.window
        if (isPaired) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // WebRTC manager lifecycle tied to pairing state.
    LaunchedEffect(signalingState) {
        when (val state = signalingState) {
            is SignalingState.Paired -> {
                isScanning = false
                cameraActive = false
                streamStatus = "Paired. Preparing camera..."

                val manager = WebRTCManager(
                    context = context,
                    lifecycleOwner = lifecycleOwner,
                    signalingClient = signalingClient,
                    onStatusChanged = { status ->
                        Handler(Looper.getMainLooper()).post { streamStatus = status }
                    },
                    onConnectionLost = {
                        signalingClient.reconnect()
                    }
                )

                synchronized(messageLock) {
                    val previousManager = webRtcManagerRef.getAndSet(manager)
                    previousManager?.stop()
                    activeManager = manager

                    pendingMessages.forEach { message ->
                        manager.handleSignalingMessage(message)
                    }
                    pendingMessages.clear()
                }
            }

            is SignalingState.Disconnected,
            is SignalingState.Rejected,
            is SignalingState.Failed -> {
                val manager = synchronized(messageLock) {
                    pendingMessages.clear()
                    webRtcManagerRef.getAndSet(null)
                }
                manager?.stop()
                activeManager = null

                if (state is SignalingState.Disconnected) {
                    streamStatus = "Disconnected"
                }
            }

            is SignalingState.Connecting,
            is SignalingState.AwaitingApproval -> Unit
        }
    }

    DisposableEffect(signalingClient) {
        onDispose {
            val manager = synchronized(messageLock) {
                pendingMessages.clear()
                webRtcManagerRef.getAndSet(null)
            }
            manager?.stop()
            signalingClient.disconnect()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF151D2D), CamBackground, Color(0xFF101722))
                )
            )
    ) {
        if (isPaired) {
            LiveCameraStudio(
                manager = activeManager,
                streamStatus = streamStatus,
                sessionId = (signalingState as? SignalingState.Paired)?.sessionId ?: "",
                onDisconnect = {
                    signalingClient.disconnect()
                    signalingState = SignalingState.Disconnected
                }
            )
        } else {
            ConnectionScreen(
                cameraActive = cameraActive,
                isScanning = isScanning,
                hasPermission = hasPermission,
                desktopUrlInput = desktopUrlInput,
                onDesktopUrlChange = { desktopUrlInput = it },
                permissionMessage = permissionMessage,
                signalingState = signalingState,
                streamStatus = streamStatus,
                onStartCamera = {
                    if (hasPermission) {
                        cameraActive = true
                        isScanning = false
                    } else {
                        scanAfterPermission = false
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                onStopCamera = { cameraActive = false },
                onStartScanning = {
                    permissionMessage = null
                    if (hasPermission) {
                        cameraActive = false
                        isScanning = true
                    } else {
                        scanAfterPermission = true
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                onStopScanning = { isScanning = false },
                onQrScanned = { url ->
                    desktopUrlInput = url
                    isScanning = false
                    cameraActive = false
                    signalingClient.connect(url)
                },
                onConnect = { url -> signalingClient.connect(url) }
            )
        }
    }
}

// --------------------------------------------------
// CONNECTION SCREEN
// --------------------------------------------------

@Composable
private fun ConnectionScreen(
    cameraActive: Boolean,
    isScanning: Boolean,
    hasPermission: Boolean,
    desktopUrlInput: String,
    onDesktopUrlChange: (String) -> Unit,
    permissionMessage: String?,
    signalingState: SignalingState,
    streamStatus: String,
    onStartCamera: () -> Unit,
    onStopCamera: () -> Unit,
    onStartScanning: () -> Unit,
    onStopScanning: () -> Unit,
    onQrScanned: (String) -> Unit,
    onConnect: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(22.dp))
        BrandHeader()
        Spacer(modifier = Modifier.height(20.dp))
        ConnectionStatusCard(signalingState = signalingState)
        Spacer(modifier = Modifier.height(16.dp))

        // CAMERA / QR PREVIEW
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(280.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color.Black)
        ) {
            when {
                isScanning && hasPermission -> {
                    QrScannerPreview(
                        onQrCodeScanned = onQrScanned,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                cameraActive && hasPermission -> {
                    CameraPreview(modifier = Modifier.fillMaxSize())
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(text = "📷", fontSize = 44.sp)
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Your camera studio starts here",
                            color = CamText,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Scan the desktop QR code or connect directly via IP address.",
                            color = CamMuted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            if (cameraActive && !isScanning) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
                    color = Color(0xCC111827),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Text(
                        text = "CAMERA PREVIEW",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        color = CamGold,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        permissionMessage?.let {
            Text(text = it, color = CamRed, textAlign = TextAlign.Center, fontSize = 12.sp)
            Spacer(modifier = Modifier.height(10.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StudioActionButton(
                text = if (cameraActive) "Stop Preview" else "Preview Camera",
                modifier = Modifier.weight(1f),
                enabled = !isScanning &&
                    signalingState !is SignalingState.Connecting &&
                    signalingState !is SignalingState.AwaitingApproval,
                onClick = { if (cameraActive) onStopCamera() else onStartCamera() }
            )

            StudioActionButton(
                text = if (isScanning) "Cancel Scan" else "Scan Desktop QR",
                modifier = Modifier.weight(1f),
                enabled = signalingState !is SignalingState.Paired,
                onClick = { if (isScanning) onStopScanning() else onStartScanning() },
                highlighted = true
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // DIRECT / SAVED CONNECTION CARD
        DirectConnectCard(
            urlInput = desktopUrlInput,
            onUrlChange = onDesktopUrlChange,
            state = signalingState,
            onConnect = { onConnect(desktopUrlInput) }
        )

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = streamStatus,
            color = CamMuted,
            fontSize = 11.sp,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = "MAHANAIM CAM  •  YOUR PHONE. YOUR CAMERA. YOUR CHURCH.",
            color = CamMuted,
            fontSize = 9.sp,
            textAlign = TextAlign.Center,
            letterSpacing = 0.6.sp
        )

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun DirectConnectCard(
    urlInput: String,
    onUrlChange: (String) -> Unit,
    state: SignalingState,
    onConnect: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = CamSurface,
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "DESKTOP ADDRESS (WI-FI OR USB TETHERING)",
                color = CamGold,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedTextField(
                value = urlInput,
                onValueChange = onUrlChange,
                singleLine = true,
                placeholder = { Text("e.g. 192.168.1.25 or ws://192.168.1.25:8765", fontSize = 12.sp) },
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = CamTeal,
                    unfocusedBorderColor = CamSurfaceLight,
                    focusedTextColor = CamText,
                    unfocusedTextColor = CamText,
                    cursorColor = CamGold,
                    focusedContainerColor = CamSurfaceLight,
                    unfocusedContainerColor = CamSurfaceLight
                ),
                shape = RoundedCornerShape(12.dp)
            )

            Spacer(modifier = Modifier.height(12.dp))

            when (state) {
                is SignalingState.Connecting -> ConnectionProgress("Connecting to desktop...")
                is SignalingState.AwaitingApproval -> ConnectionProgress("Waiting for desktop pairing...")
                else -> {
                    if (state is SignalingState.Rejected) {
                        Text(text = state.reason, color = CamRed, fontSize = 12.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                    } else if (state is SignalingState.Failed) {
                        Text(text = state.reason, color = CamRed, fontSize = 12.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    StudioActionButton(
                        text = if (state is SignalingState.Failed || state is SignalingState.Rejected) {
                            "Retry Connection"
                        } else {
                            "Connect to Desktop"
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = urlInput.isNotBlank(),
                        highlighted = true,
                        onClick = onConnect
                    )
                }
            }
        }
    }
}

// --------------------------------------------------
// LIVE CAMERA STUDIO
// --------------------------------------------------

@Composable
private fun LiveCameraStudio(
    manager: WebRTCManager?,
    streamStatus: String,
    sessionId: String,
    onDisconnect: () -> Unit
) {
    val cameraState by (manager?.cameraState?.collectAsState() ?: remember { mutableStateOf(CameraUiState()) })
    val stats by (manager?.streamStats?.collectAsState() ?: remember { mutableStateOf(StreamStats()) })
    val deviceStatus by (manager?.deviceStatus?.collectAsState() ?: remember { mutableStateOf(DeviceStatus()) })
    val tally by (manager?.tally?.collectAsState() ?: remember { mutableStateOf(TallyState()) })

    var showGrid by remember { mutableStateOf(false) }
    var blackoutMode by remember { mutableStateOf(false) }
    var focusIndicator by remember { mutableStateOf<Offset?>(null) }

    LaunchedEffect(focusIndicator) {
        if (focusIndicator != null) {
            delay(1400)
            focusIndicator = null
        }
    }

    // Tally border color: bright red when ON AIR, amber when recording.
    val tallyBorderColor = when {
        tally.onAir -> CamRed
        tally.recording -> CamAmber
        else -> Color.Transparent
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (tallyBorderColor != Color.Transparent) {
                    Modifier.border(4.dp, tallyBorderColor)
                } else {
                    Modifier
                }
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(14.dp))

            // HEADER
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "MAHANAIM CAM",
                        color = CamText,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 19.sp,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = "LIVE CAMERA STUDIO",
                        color = CamGold,
                        fontSize = 10.sp,
                        letterSpacing = 1.5.sp
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Sanctuary Blackout / Battery Saver button
                    Surface(
                        color = CamSurfaceLight,
                        shape = RoundedCornerShape(30.dp),
                        modifier = Modifier.clickable { blackoutMode = true }
                    ) {
                        Text(
                            text = "☾ DIM",
                            color = CamGold,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }

                    // Status / Tally badge
                    val badgeColor = when {
                        tally.onAir -> CamRed
                        tally.recording -> CamAmber
                        else -> CamGreen
                    }
                    val badgeLabel = when {
                        tally.onAir -> "ON AIR"
                        tally.recording -> "REC"
                        else -> "LIVE"
                    }

                    Surface(
                        color = badgeColor.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(30.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(badgeColor)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = badgeLabel,
                                color = badgeColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // INTERACTIVE WEBRTC PREVIEW (Tap-to-focus + Pinch-to-zoom + Framing Grid)
            var previewSize by remember { mutableStateOf(IntSize.Zero) }
            val currentZoom by rememberUpdatedState(cameraState.zoom)
            val currentFront by rememberUpdatedState(cameraState.frontCamera)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(330.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.Black)
                    .onSizeChanged { previewSize = it }
                    .pointerInput(manager) {
                        detectTapGestures(
                            onTap = { offset ->
                                if (previewSize.width > 0 && previewSize.height > 0) {
                                    var nx = (offset.x / previewSize.width).coerceIn(0f, 1f)
                                    val ny = (offset.y / previewSize.height).coerceIn(0f, 1f)
                                    if (currentFront) nx = 1f - nx
                                    focusIndicator = offset
                                    manager?.focusAt(nx, ny)
                                }
                            },
                            onDoubleTap = {
                                manager?.resetFocus()
                                focusIndicator = null
                            }
                        )
                    }
                    .pointerInput(manager) {
                        detectTransformGestures { _, _, zoomChange, _ ->
                            if (zoomChange != 1f) {
                                manager?.setZoomRatio(currentZoom * zoomChange)
                            }
                        }
                    }
            ) {
                if (manager != null) {
                    WebRtcLocalPreview(manager = manager, modifier = Modifier.fillMaxSize())
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CamGold)
                    }
                }

                // Rule-of-thirds & center crosshair framing guide
                if (showGrid) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val gridColor = Color.White.copy(alpha = 0.35f)
                        val thirdW = size.width / 3f
                        val thirdH = size.height / 3f
                        drawLine(gridColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth = 1.5f)
                        drawLine(gridColor, Offset(thirdW * 2, 0f), Offset(thirdW * 2, size.height), strokeWidth = 1.5f)
                        drawLine(gridColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth = 1.5f)
                        drawLine(gridColor, Offset(0f, thirdH * 2), Offset(size.width, thirdH * 2), strokeWidth = 1.5f)
                        // Center crosshair
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        drawLine(CamGold.copy(alpha = 0.65f), Offset(cx - 16f, cy), Offset(cx + 16f, cy), strokeWidth = 2f)
                        drawLine(CamGold.copy(alpha = 0.65f), Offset(cx, cy - 16f), Offset(cx, cy + 16f), strokeWidth = 2f)
                    }
                }

                // Tap-to-focus reticle
                focusIndicator?.let { pt ->
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            color = CamGold,
                            radius = 36f,
                            center = pt,
                            style = Stroke(width = 3f)
                        )
                    }
                }

                // Top-left live pill
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
                    color = Color(0xCC111111),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (tally.onAir) CamRed else CamGreen)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (stats.width > 0) "${stats.width}×${stats.height} · ${stats.fps.roundToInt()} FPS" else streamStatus,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Top-right grid & focus-reset quick buttons
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (cameraState.focusLocked) {
                        Surface(
                            color = CamGold.copy(alpha = 0.9f),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.clickable { manager?.resetFocus() }
                        ) {
                            Text(
                                text = "AF LOCK · TAP RESET",
                                color = Color.Black,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                    }

                    Surface(
                        color = if (showGrid) CamTeal else Color(0xCC111111),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.clickable { showGrid = !showGrid }
                    ) {
                        Text(
                            text = "GRID",
                            color = Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }

                // Bottom-left hint
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(12.dp),
                    color = Color(0xAA111111),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = "Tap to focus • Pinch to zoom",
                        color = CamMuted,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                    )
                }

                // Minimal Mahanaim Gospel Ministries stream logo badge
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp),
                    color = Color(0xE6FFFFFF),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.church_logo),
                        contentDescription = "Mahanaim Gospel Ministries",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .height(26.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // LIVE METRICS STRIP
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val bitrateLabel = when {
                    stats.bitrateKbps >= 1000 -> "${"%.1f".format(stats.bitrateKbps / 1000f)} Mbps"
                    stats.bitrateKbps > 0 -> "${stats.bitrateKbps} kbps"
                    else -> "${cameraState.quality.maxBitrateKbps(cameraState.fps) / 1000} Mbps"
                }
                MetricCard(
                    title = "BITRATE",
                    value = bitrateLabel,
                    modifier = Modifier.weight(1f)
                )
                MetricCard(
                    title = "CODEC",
                    value = stats.codec.ifBlank { "H264" },
                    modifier = Modifier.weight(1f)
                )
                val batteryText = if (deviceStatus.batteryPercent >= 0) {
                    "${deviceStatus.batteryPercent}%${if (deviceStatus.charging) " ⚡" else ""} · ${deviceStatus.temperatureC.roundToInt()}°C"
                } else {
                    "—"
                }
                MetricCard(
                    title = "PHONE",
                    value = batteryText,
                    modifier = Modifier.weight(1.2f)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // CAMERA CONTROLS CARD
            Text(
                text = "CAMERA CONTROLS",
                color = CamGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp
            )

            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = CamSurface,
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    // CAMERA SOURCE + TORCH
                    Text(
                        text = "CAMERA & LIGHT",
                        color = CamMuted,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        letterSpacing = 1.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { manager?.switchCamera() },
                            enabled = manager != null && cameraState.hasFrontCamera,
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp),
                            shape = RoundedCornerShape(13.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CamTeal,
                                contentColor = CamText,
                                disabledContainerColor = CamSurfaceLight
                            )
                        ) {
                            Text(
                                text = if (cameraState.frontCamera) "⇄ Front Camera" else "⇄ Rear Camera",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Button(
                            onClick = { manager?.setTorch(!cameraState.torch) },
                            enabled = manager != null && cameraState.hasFlash,
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp),
                            shape = RoundedCornerShape(13.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (cameraState.torch) CamGold else CamSurfaceLight,
                                contentColor = if (cameraState.torch) Color.Black else CamText,
                                disabledContainerColor = CamSurfaceLight
                            )
                        ) {
                            Text(
                                text = if (cameraState.torch) "☀ Torch ON" else "☀ Torch OFF",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider(color = CamSurfaceLight)
                    Spacer(modifier = Modifier.height(14.dp))

                    // ZOOM SLIDER + QUICK PRESETS
                    val maxZoom = cameraState.maxZoom.coerceAtLeast(1f)
                    val minZoom = cameraState.minZoom.coerceAtMost(1f)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("ZOOM", color = CamMuted, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 1.sp)
                        Text(
                            text = "${"%.1f".format(cameraState.zoom)}×",
                            color = CamGold,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                    Slider(
                        value = cameraState.zoom.coerceIn(minZoom, maxZoom.coerceAtLeast(minZoom + 0.01f)),
                        onValueChange = { manager?.setZoomRatio(it) },
                        valueRange = minZoom..maxZoom.coerceAtLeast(minZoom + 0.01f),
                        enabled = manager != null && maxZoom > minZoom + 0.05f,
                        colors = SliderDefaults.colors(
                            thumbColor = CamGold,
                            activeTrackColor = CamTeal,
                            inactiveTrackColor = CamSurfaceLight
                        )
                    )

                    val zoomPresets = remember(minZoom, maxZoom) {
                        buildList {
                            if (minZoom < 0.9f) add(minZoom)
                            listOf(1f, 2f, 3f, 5f).forEach { if (it <= maxZoom) add(it) }
                        }
                    }
                    if (zoomPresets.size > 1) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            zoomPresets.forEach { preset ->
                                val selected = kotlin.math.abs(cameraState.zoom - preset) < 0.15f
                                FilterChip(
                                    selected = selected,
                                    onClick = { manager?.setZoomRatio(preset) },
                                    label = { Text("${"%.1f".format(preset)}×", fontSize = 11.sp) },
                                    modifier = Modifier.weight(1f),
                                    colors = studioChipColors()
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = CamSurfaceLight)
                    Spacer(modifier = Modifier.height(14.dp))

                    // EXPOSURE + AE/AWB LOCK
                    val evSupported = cameraState.exposureMin < cameraState.exposureMax
                    val evValue = cameraState.exposureIndex * cameraState.exposureStep
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("EXPOSURE (EV)", color = CamMuted, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 1.sp)
                        Text(
                            text = if (evValue >= 0) "+${"%.1f".format(evValue)} EV" else "${"%.1f".format(evValue)} EV",
                            color = CamGold,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                    if (evSupported) {
                        Slider(
                            value = cameraState.exposureIndex.toFloat(),
                            onValueChange = { manager?.setExposure(it.roundToInt()) },
                            valueRange = cameraState.exposureMin.toFloat()..cameraState.exposureMax.toFloat(),
                            enabled = manager != null,
                            colors = SliderDefaults.colors(
                                thumbColor = CamGold,
                                activeTrackColor = CamTeal,
                                inactiveTrackColor = CamSurfaceLight
                            )
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = cameraState.aeLock,
                            onClick = { manager?.setAeLock(!cameraState.aeLock) },
                            label = { Text("Lock Exposure", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f),
                            colors = studioChipColors()
                        )
                        FilterChip(
                            selected = cameraState.awbLock,
                            onClick = { manager?.setAwbLock(!cameraState.awbLock) },
                            label = { Text("Lock WB", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f),
                            colors = studioChipColors()
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = CamSurfaceLight)
                    Spacer(modifier = Modifier.height(14.dp))

                    // WHITE BALANCE
                    Text("WHITE BALANCE", color = CamMuted, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 1.sp)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        cameraState.supportedWhiteBalance.forEach { wb ->
                            FilterChip(
                                selected = cameraState.whiteBalance == wb,
                                onClick = { manager?.setWhiteBalance(wb) },
                                label = { Text(wb.label, fontSize = 11.sp) },
                                colors = studioChipColors()
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = CamSurfaceLight)
                    Spacer(modifier = Modifier.height(14.dp))

                    // STREAM QUALITY & FPS
                    Text("STREAM QUALITY & FPS", color = CamMuted, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 1.sp)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StreamQuality.entries.forEach { quality ->
                            FilterChip(
                                selected = cameraState.quality == quality,
                                onClick = { manager?.setQuality(quality) },
                                label = { Text(quality.label, fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                                modifier = Modifier.weight(1f),
                                colors = studioChipColors()
                            )
                        }
                    }

                    if (cameraState.supportedFps.size > 1) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            cameraState.supportedFps.forEach { fps ->
                                FilterChip(
                                    selected = cameraState.fps == fps,
                                    onClick = { manager?.setFps(fps) },
                                    label = { Text("$fps FPS", fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                                    modifier = Modifier.weight(1f),
                                    colors = studioChipColors()
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = CamSurfaceLight)
                    Spacer(modifier = Modifier.height(14.dp))

                    // ORIENTATION LOCK & PRO TOGGLES
                    Text("ORIENTATION & IMAGE", color = CamMuted, fontWeight = FontWeight.Bold, fontSize = 10.sp, letterSpacing = 1.sp)
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OrientationLock.entries.forEach { lock ->
                            FilterChip(
                                selected = cameraState.orientationLock == lock,
                                onClick = { manager?.setOrientationLock(lock) },
                                label = { Text(lock.label, fontSize = 11.sp) },
                                modifier = Modifier.weight(1f),
                                colors = studioChipColors()
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (cameraState.stabilizationSupported) {
                            FilterChip(
                                selected = cameraState.stabilization,
                                onClick = { manager?.setStabilization(!cameraState.stabilization) },
                                label = { Text("Stabilization", fontSize = 11.sp) },
                                modifier = Modifier.weight(1f),
                                colors = studioChipColors()
                            )
                        }
                        FilterChip(
                            selected = cameraState.lowLight,
                            onClick = { manager?.setLowLight(!cameraState.lowLight) },
                            label = { Text("Low-Light", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f),
                            colors = studioChipColors()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // SESSION INFO
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = CamSurface,
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("DESKTOP SESSION", color = CamGold, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(sessionId.take(16), color = CamText, fontSize = 12.sp)
                    }
                    Text(
                        text = if (stats.qualityLimitation == "none") "Healthy" else "Limit: ${stats.qualityLimitation}",
                        color = if (stats.qualityLimitation == "none") CamGreen else CamAmber,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // DISCONNECT
            Button(
                onClick = onDisconnect,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF47303A))
            ) {
                Text(
                    text = "DISCONNECT STREAM",
                    color = Color(0xFFFFA6AE),
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
        }

        // SANCTUARY BLACKOUT / BATTERY-SAVER OVERLAY
        if (blackoutMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable { blackoutMode = false },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (tally.onAir) CamRed else CamGreen.copy(alpha = 0.5f))
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = if (tally.onAir) "ON AIR" else "STREAMING ACTIVE",
                        color = if (tally.onAir) CamRed else Color(0xFF555555),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Tap anywhere to wake screen",
                        color = Color(0xFF3A3A3A),
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun studioChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = CamTeal,
    selectedLabelColor = CamText,
    containerColor = CamSurfaceLight,
    labelColor = CamMuted
)

// --------------------------------------------------
// WEBRTC LOCAL PREVIEW
// --------------------------------------------------

@Composable
private fun WebRtcLocalPreview(
    manager: WebRTCManager,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val renderer = remember(context) { SurfaceViewRenderer(context) }

    DisposableEffect(manager, renderer) {
        val attached = manager.attachLocalPreviewRenderer(renderer)
        Log.d(TAG, "Local WebRTC preview attached: $attached")
        onDispose { manager.detachLocalPreviewRenderer() }
    }

    AndroidView(modifier = modifier, factory = { renderer })
}

// --------------------------------------------------
// BRAND HEADER & SHARED CARDS
// --------------------------------------------------

@Composable
private fun BrandHeader() {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = "MAHANAIM CAM",
            color = CamText,
            fontSize = 25.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )
        Spacer(modifier = Modifier.height(5.dp))
        Text(
            text = "CHURCH WEBCAM",
            color = CamGold,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Your Phone. Your Camera. Your Church.",
            color = CamMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun ConnectionStatusCard(signalingState: SignalingState) {
    val connected = signalingState is SignalingState.Paired
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = CamSurface,
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier.padding(15.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (connected) CamGreen else CamGold)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    text = when (signalingState) {
                        is SignalingState.Disconnected -> "Not connected"
                        is SignalingState.Connecting -> "Connecting"
                        is SignalingState.AwaitingApproval -> "Waiting for approval"
                        is SignalingState.Paired -> "Connected"
                        is SignalingState.Rejected -> "Pairing rejected"
                        is SignalingState.Failed -> "Connection failed"
                    },
                    color = CamText,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )
                Text(
                    text = when (signalingState) {
                        is SignalingState.Disconnected -> "Scan the desktop QR code or enter its IP"
                        is SignalingState.Connecting -> "Connecting to desktop..."
                        is SignalingState.AwaitingApproval -> "Waiting for desktop pairing response"
                        is SignalingState.Paired -> "Desktop pairing successful"
                        is SignalingState.Rejected -> signalingState.reason
                        is SignalingState.Failed -> signalingState.reason
                    },
                    color = CamMuted,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun ConnectionProgress(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(
            modifier = Modifier.size(20.dp),
            color = CamGold,
            strokeWidth = 2.dp
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(text = text, color = CamMuted, fontSize = 12.sp)
    }
}

@Composable
private fun StudioActionButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(13.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (highlighted) CamTeal else CamSurfaceLight,
            contentColor = CamText,
            disabledContainerColor = CamSurface,
            disabledContentColor = CamMuted
        )
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun MetricCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        color = CamSurface,
        shape = RoundedCornerShape(13.dp)
    ) {
        Column(modifier = Modifier.padding(11.dp)) {
            Text(text = title, color = CamMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = value, color = CamGold, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

// --------------------------------------------------
// CAMERA PREVIEW BEFORE STREAMING
// --------------------------------------------------

@Composable
private fun CameraPreview(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val previewView = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    DisposableEffect(lifecycleOwner, previewView) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        var cameraProvider: ProcessCameraProvider? = null
        var disposed = false
        var cameraBound = false
        val executor = ContextCompat.getMainExecutor(context)

        cameraProviderFuture.addListener({
            if (disposed) return@addListener
            try {
                val provider = cameraProviderFuture.get()
                cameraProvider = provider
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                cameraBound = true
            } catch (exception: Exception) {
                Log.e(TAG, "Camera preview failed", exception)
            }
        }, executor)

        onDispose {
            disposed = true
            if (cameraBound) cameraProvider?.unbindAll()
        }
    }

    AndroidView(modifier = modifier, factory = { previewView })
}
