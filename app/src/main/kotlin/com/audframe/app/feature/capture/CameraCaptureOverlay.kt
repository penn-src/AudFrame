package com.audframe.app.feature.capture

import android.Manifest
import android.content.pm.PackageManager
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.audframe.app.R
import com.audframe.app.ui.components.EchoHaptics
import com.audframe.app.recording.RecordingFormat
import com.audframe.app.recording.RecordingLiveState
import kotlinx.coroutines.channels.ReceiveChannel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class CameraCaptureRequest(val sessionId: String, val offsetMs: Long)

@Composable
fun CameraCaptureOverlay(
    sessionId: String,
    live: RecordingLiveState,
    cameraPermissionGranted: Boolean,
    captureRequests: ReceiveChannel<CameraCaptureRequest>,
    anchorState: RecordingAnchorUiState,
    onAnchorEvent: (RecordingAnchorUiEvent) -> Unit,
    readCurrentOffsetMs: () -> Long,
    onPhotoCaptured: (sessionId: String, offsetMs: Long, rotationDegrees: Int, jpegBytes: ByteArray) -> Unit,
    onCaptureFailed: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val previewView = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
    }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var cameraError by remember { mutableStateOf(false) }
    var cameraReady by remember { mutableStateOf(false) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    val cameraExecutor: ExecutorService = remember { Executors.newSingleThreadExecutor() }
    val latestOffsetReader by rememberUpdatedState(readCurrentOffsetMs)
    val latestSessionId by rememberUpdatedState(sessionId)
    val latestPhotoCallback by rememberUpdatedState(onPhotoCaptured)
    val latestFailureCallback by rememberUpdatedState(onCaptureFailed)

    DisposableEffect(cameraExecutor) {
        onDispose { cameraExecutor.shutdown() }
    }
    DisposableEffect(context, lifecycleOwner, previewView, cameraPermissionGranted) {
        if (!cameraPermissionGranted || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ||
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        ) {
            cameraError = true
            onDispose {
                cameraReady = false
                imageCapture = null
                camera = null
            }
        } else {
            var provider: ProcessCameraProvider? = null
            var disposed = false
            try {
                val providerFuture = ProcessCameraProvider.getInstance(context)
                providerFuture.addListener({
                    if (disposed) return@addListener
                    try {
                        val availableProvider = providerFuture.get()
                        provider = availableProvider
                        val preview = Preview.Builder().build().apply {
                            surfaceProvider = previewView.surfaceProvider
                        }
                        val capture = ImageCapture.Builder()
                            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                            .build()
                        capture.targetRotation = previewView.display?.rotation ?: Surface.ROTATION_0
                        availableProvider.unbindAll()
                        val boundCamera = availableProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            capture,
                        )
                        imageCapture = capture
                        camera = boundCamera
                        cameraError = false
                        cameraReady = true
                    } catch (_: Exception) {
                        cameraError = true
                        cameraReady = false
                    }
                }, ContextCompat.getMainExecutor(context))
            } catch (_: Exception) {
                cameraError = true
                cameraReady = false
            }
            onDispose {
                disposed = true
                provider?.unbindAll()
                cameraReady = false
                imageCapture = null
                camera = null
            }
        }
    }

    val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
    LaunchedEffect(hasFlash) {
        if (!hasFlash) flashMode = ImageCapture.FLASH_MODE_OFF
    }
    androidx.compose.runtime.SideEffect {
        imageCapture?.flashMode = if (hasFlash) flashMode else ImageCapture.FLASH_MODE_OFF
    }

    val capturePhoto: (CameraCaptureRequest?) -> Unit = { request ->
        val capture = imageCapture
        if (capture == null || !cameraReady || cameraError) {
            latestFailureCallback()
        } else {
            val capturedSessionId = request?.sessionId ?: latestSessionId
            val capturedOffsetMs = request?.offsetMs ?: latestOffsetReader()
            runCatching {
                capture.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val rotationDegrees = image.imageInfo.rotationDegrees
                        val bytes = try {
                            val buffer = image.planes.firstOrNull()?.buffer?.duplicate()
                                ?: throw IllegalStateException("Captured image has no JPEG buffer")
                            ByteArray(buffer.remaining()).also(buffer::get)
                        } catch (_: Exception) {
                            latestFailureCallback()
                            null
                        } finally {
                            image.close()
                        }
                        if (bytes != null) latestPhotoCallback(capturedSessionId, capturedOffsetMs, rotationDegrees, bytes)
                    }

                    override fun onError(exception: ImageCaptureException) {
                        latestFailureCallback()
                    }
                })
            }.onSuccess {
                EchoHaptics.capture(haptics)
            }.onFailure { latestFailureCallback() }
        }
    }
    val latestCaptureAction by rememberUpdatedState(capturePhoto)
    LaunchedEffect(cameraReady, captureRequests, sessionId) {
        if (cameraReady) {
            for (request in captureRequests) {
                if (request.sessionId == sessionId) latestCaptureAction(request)
            }
        }
    }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        if (!cameraError) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        }
        Column(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CameraLiveStrip(live)
            if (anchorState.bannerAnchor != null) {
                AnchorQuickTagBanner(
                    state = anchorState,
                    anchors = anchorState.anchors,
                    onEvent = onAnchorEvent,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }
        if (cameraError) {
            Column(
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.capture_camera_unavailable), color = Color.White, style = MaterialTheme.typography.titleMedium)
                TextButtonForCameraClose(onClose)
            }
        }
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!cameraError) FlashModeControl(flashMode, hasFlash, onModeChanged = { flashMode = it })
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.capture_close_camera), tint = Color.White)
                }
                IconButton(
                    onClick = { capturePhoto(null) },
                    enabled = cameraReady && !cameraError,
                    modifier = Modifier.size(82.dp).background(Color.White, CircleShape),
                ) {
                    Icon(Icons.Rounded.PhotoCamera, contentDescription = stringResource(R.string.capture_shutter), tint = Color(0xFF242424), modifier = Modifier.size(34.dp))
                }
                Spacer(Modifier.size(48.dp))
            }
        }
    }
}

@Composable
private fun CameraLiveStrip(live: RecordingLiveState, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "recording-pulse")
    val pulseAlpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), repeatMode = RepeatMode.Reverse),
        label = "recording-pulse-alpha",
    )
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp),
        shape = RoundedCornerShape(8.dp),
        color = Color.Black.copy(alpha = 0.62f),
        contentColor = Color.White,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).alpha(pulseAlpha).background(Color(0xFFE34A4A), CircleShape))
            Text(
                stringResource(if (live.status == com.audframe.app.recording.RecordingStatus.PAUSED) R.string.recording_status_paused else R.string.recording_status_recording),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(RecordingFormat.formatDurationMs(live.elapsedMs), style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.weight(1f))
            LiveWaveform(live.leftAmplitude, live.rightAmplitude)
            Text(stringResource(R.string.capture_recording_uninterrupted), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun LiveWaveform(left: Float, right: Float) {
    Canvas(Modifier.size(width = 48.dp, height = 22.dp)) {
        val base = ((left + right) / 2f).coerceIn(0f, 1f)
        val barWidth = size.width / 13f
        repeat(9) { index ->
            val shape = 1f - kotlin.math.abs(index - 4) / 5f
            val variation = 0.25f + base * 0.72f * shape
            val barHeight = size.height * variation
            drawRoundRect(
                color = Color(0xFF67D59A),
                topLeft = androidx.compose.ui.geometry.Offset(index * barWidth * 1.45f, (size.height - barHeight) / 2f),
                size = androidx.compose.ui.geometry.Size(barWidth, barHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f),
            )
        }
    }
}

@Composable
private fun FlashModeControl(flashMode: Int, hasFlash: Boolean, onModeChanged: (Int) -> Unit) {
    val modes = listOf(
        Triple(ImageCapture.FLASH_MODE_OFF, R.string.capture_flash_off, Icons.Rounded.FlashOff),
        Triple(ImageCapture.FLASH_MODE_AUTO, R.string.capture_flash_auto, Icons.Rounded.FlashAuto),
        Triple(ImageCapture.FLASH_MODE_ON, R.string.capture_flash_on, Icons.Rounded.FlashOn),
    )
    SingleChoiceSegmentedButtonRow {
        modes.forEachIndexed { index, (mode, labelRes, icon) ->
            SegmentedButton(
                selected = flashMode == mode,
                enabled = hasFlash || mode == ImageCapture.FLASH_MODE_OFF,
                onClick = { onModeChanged(mode) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
            ) {
                Icon(icon, contentDescription = stringResource(labelRes))
            }
        }
    }
}

@Composable
private fun TextButtonForCameraClose(onClose: () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onClose) {
        Text(stringResource(R.string.capture_return_recording))
    }
}
