package com.cardashcam.app.ui.recording

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.cardashcam.app.data.local.database.DashCamDatabase
import com.cardashcam.app.data.local.repository.RoomRecordingMetadataRepository
import com.cardashcam.app.data.local.storage.ProductionRecordingStorageRepository
import com.cardashcam.app.domain.models.RecordingConfiguration
import com.cardashcam.app.domain.models.RecordingState
import com.cardashcam.app.recording.OutputFileManager
import com.cardashcam.app.service.RecordingForegroundService
import com.cardashcam.app.storage.AndroidStorageMonitor
import com.cardashcam.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Primary dashcam recording screen for the native Android application.
 * Designed for automotive phone mounts: high contrast, large touch targets (min 48dp),
 * glanceable telemetry HUD, and decoupled lifecycle-aware state management.
 */
@Composable
fun MainRecordingScreen(
    onNavigateToLibrary: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // 1. Camera & Audio permissions tracking
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        hasCameraPermission = permissions[Manifest.permission.CAMERA] ?: hasCameraPermission
    }

    // 2. State Holder instantiation
    val stateHolder = remember {
        val storageDir = File(context.filesDir, "demo_recordings")
        val storageMonitor = AndroidStorageMonitor(storageDir)
        val settingsRepo = com.cardashcam.app.data.local.settings.SharedPreferencesSettingsRepository(context)

        MainRecordingStateHolder(
            serviceState = RecordingForegroundService.serviceState,
            storageMonitor = storageMonitor,
            coroutineScope = scope,
            onStartAction = { _ ->
                val currentSettings = settingsRepo.settings.value
                RecordingForegroundService.start(context, currentSettings.toRecordingConfiguration())
            },
            onStopAction = {
                RecordingForegroundService.stop(context)
            },
            onAcknowledgeErrorAction = {
                // If service is running, let service handle it or reset companion
                RecordingForegroundService.stop(context)
            }
        )
    }

    // Keep state holder permission synchronized
    LaunchedEffect(hasCameraPermission) {
        stateHolder.setCameraPermission(hasCameraPermission)
    }

    val uiState by stateHolder.uiState.collectAsState()

    // Re-bind standby preview whenever returning to Idle state
    LaunchedEffect(uiState.isIdle, hasCameraPermission) {
        if (uiState.isIdle && hasCameraPermission) {
            RecordingForegroundService.activePreviewView?.let { pv ->
                bindStandbyPreview(context, lifecycleOwner, pv)
            }
        }
    }

    // Re-check camera permission whenever activity returns to foreground (e.g. from system settings)
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                hasCameraPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // 3. Scoped Screen-On: Keep display awake while preview/recording screen is active
    val activity = context as? Activity
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Header Bar
            MainRecordingHeaderBar(
                uiState = uiState,
                onNavigateToLibrary = onNavigateToLibrary,
                onNavigateToSettings = onNavigateToSettings
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Camera Viewfinder & HUD Box
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black)
            ) {
                if (hasCameraPermission) {
                    CameraViewfinder(
                        uiState = uiState,
                        onAttachPreview = { pv ->
                            RecordingForegroundService.activePreviewView = pv
                            if (RecordingForegroundService.isServiceRunning.value) {
                                RecordingForegroundService.attachPreview(pv)
                            } else {
                                bindStandbyPreview(context, lifecycleOwner, pv)
                            }
                        },
                        onDetachPreview = {
                            RecordingForegroundService.detachPreview()
                            RecordingForegroundService.activePreviewView = null
                        }
                    )
                } else {
                    PermissionDeniedFallback(
                        onRequestPermission = {
                            permissionLauncher.launch(
                                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                            )
                        },
                        onOpenSettings = {
                            context.startActivity(com.cardashcam.app.data.permissions.AndroidPermissionChecker.createAppSettingsIntent(context))
                        }
                    )
                }

                // HUD Overlay (telemetry, state, duration, storage, incident protection, actionable errors)
                RecordingHudOverlay(
                    uiState = uiState,
                    onProtectRecent = {
                        scope.launch {
                            val storageDir = File(context.filesDir, "demo_recordings")
                            val db = DashCamDatabase.getInstance(context)
                            val metaRepo = RoomRecordingMetadataRepository(db.recordingSessionDao(), db.videoSegmentDao())
                            val storageRepo = ProductionRecordingStorageRepository(
                                outputFileManager = OutputFileManager(storageDir),
                                metadataRepository = metaRepo,
                                storageDir = storageDir
                            )
                            storageRepo.protectRecentFootage(lookbackDurationMs = 10 * 60 * 1000L) {
                                RecordingForegroundService.protectActiveSegment()
                            }
                        }
                    },
                    onAcknowledgeError = {
                        stateHolder.onAcknowledgeErrorClicked()
                    },
                    onRetryRecording = {
                        val settingsRepo = com.cardashcam.app.data.local.settings.SharedPreferencesSettingsRepository(context)
                        stateHolder.onRetryRecordingClicked(settingsRepo.settings.value.toRecordingConfiguration())
                    },
                    onNavigateToLibrary = onNavigateToLibrary,
                    onOpenSettings = {
                        context.startActivity(com.cardashcam.app.data.permissions.AndroidPermissionChecker.createAppSettingsIntent(context))
                    }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Storage Warning Banner (if low or critical)
            if (uiState.storageStatus.isLowStorage || uiState.storageStatus.isStorageCritical) {
                StorageWarningBanner(uiState.storageStatus)
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Bottom Control Deck (Large Touch Targets for Car Mount)
            RecordingControlDeck(
                uiState = uiState,
                onStartRecording = {
                    stateHolder.onStartRecordingClicked(RecordingConfiguration(segmentDurationSeconds = 180))
                },
                onStopRecording = {
                    stateHolder.onStopRecordingClicked()
                }
            )

            Spacer(modifier = Modifier.height(6.dp))

            // Automotive Driver Advisory
            Text(
                text = "SETUP BEFORE DRIVING • DO NOT INTERACT WHILE VEHICLE IS IN MOTION",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                textAlign = TextAlign.Center,
                fontSize = 9.sp,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun MainRecordingHeaderBar(
    uiState: MainRecordingUiState,
    onNavigateToLibrary: () -> Unit,
    onNavigateToSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // App Title
        Text(
            text = "CarDashCam",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )

        // Navigation Entry Points & Power Status
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Power Indicator Pill
            val autoState = uiState.autoRecordingState
            val powerText = if (autoState.isPowerConnected) {
                "⚡ ${autoState.powerSource.name}"
            } else {
                "🔋 Battery"
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(16.dp)
            ) {
                Text(
                    text = powerText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (autoState.isPowerConnected) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }

            // Library Button
            OutlinedButton(
                onClick = onNavigateToLibrary,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(36.dp)
            ) {
                Text("Library", fontSize = 12.sp)
            }

            // Settings Button
            OutlinedButton(
                onClick = onNavigateToSettings,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(36.dp)
            ) {
                Text("Settings", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun CameraViewfinder(
    uiState: MainRecordingUiState,
    onAttachPreview: (PreviewView) -> Unit,
    onDetachPreview: () -> Unit
) {
    AndroidView(
        factory = { ctx ->
            PreviewView(ctx).also { pv ->
                onAttachPreview(pv)
            }
        },
        update = { pv ->
            onAttachPreview(pv)
        },
        modifier = Modifier.fillMaxSize()
    )

    DisposableEffect(Unit) {
        onDispose {
            onDetachPreview()
        }
    }
}

@Composable
private fun PermissionDeniedFallback(
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "📷",
            fontSize = 48.sp
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Camera & Audio Access Required",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = HighContrastText
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Car Dash Cam requires camera and microphone access to stream live video and record driving segments with sound safely.",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(16.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onRequestPermission,
                colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(48.dp)
            ) {
                Text("Grant Permission", fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = onOpenSettings,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(48.dp)
            ) {
                Text("App Settings", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun RecordingHudOverlay(
    uiState: MainRecordingUiState,
    onProtectRecent: () -> Unit,
    onAcknowledgeError: () -> Unit,
    onRetryRecording: () -> Unit,
    onNavigateToLibrary: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Top HUD Row: Recording State + Storage Status
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Recording State Badge
            RecordingStatePill(uiState.recordingState)

            // Storage Status Badge
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    text = "💾 ${uiState.storageStatus.formatAvailable()}",
                    color = if (uiState.storageStatus.isLowStorage) AlertRed else HighContrastText,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // Center: Actionable Error Alert Card (if in Error state)
        if (uiState.isError) {
            val recError = (uiState.recordingState as? com.cardashcam.app.domain.models.RecordingState.Error)?.error
            val isPermError = recError is com.cardashcam.app.domain.models.RecordingError.PermissionMissing
            val isStorageError = recError is com.cardashcam.app.domain.models.RecordingError.StorageExhausted ||
                    recError is com.cardashcam.app.domain.models.RecordingError.StorageUnavailable

            Surface(
                color = DarkSurface,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .border(1.dp, AlertRed, RoundedCornerShape(8.dp))
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "⚠️ RECORDING HALTED",
                        color = AlertRed,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = uiState.userFeedbackMessage ?: recError?.message ?: "Hardware fault occurred",
                        color = HighContrastText,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (isPermError) {
                            Button(
                                onClick = onOpenSettings,
                                colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.height(40.dp)
                            ) {
                                Text("Open Settings", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        } else if (isStorageError) {
                            Button(
                                onClick = onNavigateToLibrary,
                                colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.height(40.dp)
                            ) {
                                Text("Manage Library", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Button(
                                onClick = onRetryRecording,
                                colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.height(40.dp)
                            ) {
                                Text("Retry", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        OutlinedButton(
                            onClick = onAcknowledgeError,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.height(40.dp)
                        ) {
                            Text("Dismiss", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // Bottom HUD Row: Session/Segment Info + Elapsed Monotonic Timer
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            // Session / Segment info
            Column {
                val session = uiState.activeSession
                if (session != null) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = "SESSION: ${session.id.take(8)}",
                            color = AccentBlue,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                val seg = uiState.activeSegment
                if (seg != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Surface(
                        color = Color.Black.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = "SEG #${seg.sequenceNumber}",
                            color = HighContrastText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Center: Incident Protect Action Button
            var protectFeedback by remember { mutableStateOf(false) }
            val hudScope = rememberCoroutineScope()

            FilledTonalButton(
                onClick = {
                    onProtectRecent()
                    protectFeedback = true
                    hudScope.launch {
                        delay(2000)
                        protectFeedback = false
                    }
                },
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (protectFeedback) SuccessGreen else Color.Black.copy(alpha = 0.65f),
                    contentColor = if (protectFeedback) Color.Black else WarningAmber
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Text(
                    text = if (protectFeedback) "✓ PROTECTED" else "🛡 PROTECT",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // Elapsed Recording Duration (Large high-contrast display)
            Surface(
                color = Color.Black.copy(alpha = 0.7f),
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = uiState.formattedDuration(),
                    color = if (uiState.isRecording) SuccessGreen else HighContrastText,
                    fontSize = 22.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun RecordingStatePill(state: RecordingState) {
    val infiniteTransition = rememberInfiniteTransition(label = "rec_blink")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "blink_alpha"
    )

    Surface(
        color = Color.Black.copy(alpha = 0.7f),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            when (state) {
                is RecordingState.Recording -> {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(AlertRed.copy(alpha = alpha))
                    )
                    Text("REC", color = AlertRed, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                is RecordingState.Preparing -> {
                    Text("PREPARING...", color = Color(0xFFF59E0B), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                is RecordingState.RotatingSegment -> {
                    Text("ROTATING...", color = AccentBlue, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                is RecordingState.Stopping -> {
                    Text("STOPPING...", color = Color(0xFFF59E0B), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                is RecordingState.Error -> {
                    Text("ERROR", color = AlertRed, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                is RecordingState.RecoveryRequired -> {
                    Text("RECOVERY", color = Color(0xFFF59E0B), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                is RecordingState.Idle -> {
                    Text("STANDBY", color = SecondaryText, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun StorageWarningBanner(storageStatus: com.cardashcam.app.storage.StorageStatus) {
    val bgColor = if (storageStatus.isStorageCritical) AlertRed else Color(0xFFD97706)
    val text = if (storageStatus.isStorageCritical) {
        "CRITICAL STORAGE: Only ${storageStatus.formatAvailable()} remaining! Recording may stop."
    } else {
        "LOW STORAGE WARNING: ${storageStatus.formatAvailable()} remaining."
    }

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = text,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun RecordingControlDeck(
    uiState: MainRecordingUiState,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Start Recording Button (Min height 56dp for driving mount)
        val canStart = uiState.isIdle && !uiState.isActionInProgress && uiState.hasCameraPermission
        Button(
            onClick = onStartRecording,
            enabled = canStart,
            colors = ButtonDefaults.buttonColors(
                containerColor = AccentBlue,
                disabledContainerColor = DarkSurfaceVariant
            ),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            Text(
                text = "START RECORDING",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = if (canStart) DarkBackground else SecondaryText
            )
        }

        // Stop Recording Button
        val canStop = (uiState.isRecording || uiState.isRotating || uiState.isPreparing) && !uiState.isActionInProgress
        Button(
            onClick = onStopRecording,
            enabled = canStop,
            colors = ButtonDefaults.buttonColors(
                containerColor = AlertRed,
                disabledContainerColor = DarkSurfaceVariant
            ),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            Text(
                text = "STOP RECORDING",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = if (canStop) Color.White else SecondaryText
            )
        }
    }
}

/**
 * Binds CameraX Preview use case when recording is in Idle / Standby mode.
 */
private fun bindStandbyPreview(
    context: Context,
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    previewView: PreviewView
) {
    try {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            try {
                val cameraProvider = cameraProviderFuture.get()
                cameraProvider.unbindAll()

                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
                cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, preview)
            } catch (e: Exception) {
                // If camera is already held by foreground service or unavailable, ignore
            }
        }, ContextCompat.getMainExecutor(context))
    } catch (e: Exception) {
        // Standby preview failure fallback
    }
}
