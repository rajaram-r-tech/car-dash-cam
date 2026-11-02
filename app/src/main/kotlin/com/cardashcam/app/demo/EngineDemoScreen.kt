package com.cardashcam.app.demo

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.recording.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun EngineDemoScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var engine by remember { mutableStateOf<ProductionRecordingEngine?>(null) }
    var recordingState by remember { mutableStateOf<RecordingState>(RecordingState.Idle) }
    val finalizedList = remember { mutableStateListOf<VideoSegment>() }
    var statusMessage by remember { mutableStateOf("Ready to initialize.") }
    var selectedDurationSeconds by remember { mutableIntStateOf(10) } // Default 10s for fast rotation demonstration
    var autoCoordinator by remember { mutableStateOf<com.cardashcam.app.domain.power.AutoRecordingCoordinator?>(null) }
    var autoRecordingState by remember { mutableStateOf(com.cardashcam.app.domain.power.AutoRecordingState()) }

    // Initialize recording engine once PreviewView is available
    LaunchedEffect(hasCameraPermission, previewViewRef) {
        if (hasCameraPermission && previewViewRef != null && engine == null) {
            val baseDir = File(context.filesDir, "demo_recordings")
            val outputFileManager = OutputFileManager(baseDir)
            val db = com.cardashcam.app.data.local.database.DashCamDatabase.getInstance(context)
            val repo = com.cardashcam.app.data.local.repository.RoomRecordingMetadataRepository(
                db.recordingSessionDao(),
                db.videoSegmentDao()
            )

            // Preload existing persisted recordings from Room
            launch {
                when (val existing = repo.getAllSegments()) {
                    is com.cardashcam.app.core.AppResult.Success -> {
                        finalizedList.clear()
                        finalizedList.addAll(existing.data)
                    }
                    else -> {}
                }
            }

            val pipeline = CameraXCapturePipeline(context, lifecycleOwner, previewViewRef)
            val eng = ProductionRecordingEngine(
                capturePipeline = pipeline,
                outputFileManager = outputFileManager,
                metadataRepository = repo,
                coroutineScope = scope
            )
            engine = eng

            val notifManager = com.cardashcam.app.service.DashCamNotificationManager(context)

            // Collect state
            launch {
                eng.state.collectLatest { state ->
                    recordingState = state
                    if (state !is RecordingState.Idle) {
                        notifManager.updateNotification(state)
                    } else {
                        notifManager.cancelNotification()
                    }
                }
            }

            // Collect finalized segments
            launch {
                eng.finalizedSegments.collectLatest { segment ->
                    finalizedList.add(0, segment)
                    statusMessage = "Segment #${segment.sequenceNumber} finalized (${segment.fileSizeBytes / 1024} KB)"
                }
            }

            // P09: Initialize charging detection and auto-recording coordinator
            val chargingDetector = com.cardashcam.app.power.AndroidChargingStateDetector(context)
            val autoPrefs = com.cardashcam.app.power.SharedPreferencesAutoRecordingPreferences(context)
            val permChecker = com.cardashcam.app.power.AndroidCameraStartPermissionChecker(context)
            val scheduler = com.cardashcam.app.power.CoroutineGracePeriodScheduler(scope)
            val coord = com.cardashcam.app.domain.power.AutoRecordingCoordinator(
                chargingDetector = chargingDetector,
                recordingController = eng.asRecordingController(),
                preferences = autoPrefs,
                permissionChecker = permChecker,
                scheduler = scheduler,
                coroutineScope = scope
            )
            autoCoordinator = coord
            coord.start()

            launch {
                coord.state.collectLatest { pState ->
                    autoRecordingState = pState
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            autoCoordinator?.stop()
            engine?.release()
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
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Header Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        engine?.release()
                        onNavigateBack()
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("← Back")
                }

                Text(
                    text = "Recording Engine Demo",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                // State Badge
                StateBadge(recordingState)
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (!hasCameraPermission) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Camera permission is required for the Dashcam recording pipeline.",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                            Text("Grant Camera Permission")
                        }
                    }
                }
            } else {
                // Viewport with live overlay indicators
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black)
                ) {
                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).also { pv ->
                                previewViewRef = pv
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Overlay HUD
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            HudRecordingIndicator(recordingState)

                            val activeSeg = engine?.activeSegment
                            if (activeSeg != null) {
                                Surface(
                                    color = Color.Black.copy(alpha = 0.6f),
                                    shape = RoundedCornerShape(4.dp)
                                ) {
                                    Text(
                                        text = "SEG #${activeSeg.sequenceNumber}",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }

                        val activeSession = engine?.activeSession
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (activeSession != null) {
                                Surface(
                                    color = Color.Black.copy(alpha = 0.6f),
                                    shape = RoundedCornerShape(4.dp)
                                ) {
                                    Text(
                                        text = "SESSION: ${activeSession.id.take(8)}...",
                                        color = Color.Cyan,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            } else {
                                Spacer(modifier = Modifier.width(1.dp))
                            }

                            // Power & Auto-Recording HUD Badge
                            Surface(
                                color = Color.Black.copy(alpha = 0.65f),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    val powerText = if (autoRecordingState.isPowerConnected) {
                                        "⚡ ${autoRecordingState.powerSource.name}"
                                    } else {
                                        "🔋 Battery"
                                    }
                                    Text(
                                        text = powerText,
                                        color = if (autoRecordingState.isPowerConnected) Color.Green else Color.LightGray,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )

                                    if (autoRecordingState.isGracePeriodActive) {
                                        Text(
                                            text = "• ⏱️ Grace ${autoRecordingState.gracePeriodRemainingSeconds}s",
                                            color = Color.Yellow,
                                            fontSize = 10.sp
                                        )
                                    } else if (autoRecordingState.isManualOverrideActive) {
                                        Text(
                                            text = "• 🛑 Manual Stop",
                                            color = Color.Red,
                                            fontSize = 10.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Control Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val isIdle = recordingState is RecordingState.Idle
                    val isRecording = recordingState is RecordingState.Recording
                    val isError = recordingState is RecordingState.Error

                    Button(
                        onClick = {
                            val eng = engine ?: return@Button
                            scope.launch {
                                statusMessage = "Starting recording session..."
                                val config = RecordingConfiguration(
                                    segmentDurationSeconds = selectedDurationSeconds
                                )
                                val res = if (autoCoordinator != null) {
                                    autoCoordinator?.onUserManualStart(config)
                                    AppResult.Success(eng.activeSession ?: RecordingSession(id = "manual", startTimestampUtc = System.currentTimeMillis(), trigger = RecordingTrigger.MANUAL, configuration = config))
                                } else {
                                    eng.startRecording(RecordingTrigger.MANUAL, config)
                                }
                                statusMessage = if (res is AppResult.Success) {
                                    "Recording active: Session ${res.data.id.take(8)}"
                                } else {
                                    "Start failed: ${(res as AppResult.Failure).error.message}"
                                }
                            }
                        },
                        enabled = isIdle,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Start")
                    }

                    Button(
                        onClick = {
                            val eng = engine ?: return@Button
                            scope.launch {
                                statusMessage = "Rotating segment..."
                                val res = eng.rotateSegment()
                                statusMessage = if (res is AppResult.Success) {
                                    "Rotated to next segment. Prior segment finalized."
                                } else {
                                    "Rotation failed: ${(res as AppResult.Failure).error.message}"
                                }
                            }
                        },
                        enabled = isRecording,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                        modifier = Modifier.weight(1.2f)
                    ) {
                        Text("Rotate Now")
                    }

                    Button(
                        onClick = {
                            val eng = engine ?: return@Button
                            scope.launch {
                                statusMessage = "Stopping session and finalizing output..."
                                val coord = autoCoordinator
                                val res = if (coord != null && autoRecordingState.isPowerConnected) {
                                    coord.onUserManualStop()
                                    AppResult.Success(Unit)
                                } else {
                                    eng.stopRecording(StopReason.USER_REQUESTED)
                                }
                                statusMessage = if (res is AppResult.Success) {
                                    "Stopped. Segment finalized."
                                } else {
                                    "Stop error: ${(res as AppResult.Failure).error.message}"
                                }
                            }
                        },
                        enabled = isRecording || recordingState is RecordingState.RotatingSegment,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Stop")
                    }
                }

                if (recordingState is RecordingState.Error) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = {
                            val eng = engine ?: return@Button
                            scope.launch {
                                eng.acknowledgeError()
                                statusMessage = "Error acknowledged. Engine reset to Idle."
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Acknowledge Error & Reset")
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Auto-recording power trigger toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "⚡ Auto-Record on Power",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (autoRecordingState.isPowerConnected) "Power: ${autoRecordingState.powerSource.name}" else "Power: Disconnected",
                            fontSize = 11.sp,
                            color = if (autoRecordingState.isPowerConnected) Color(0xFF4CAF50) else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    val prefs = remember { com.cardashcam.app.power.SharedPreferencesAutoRecordingPreferences(context) }
                    var isAutoEnabled by remember { mutableStateOf(prefs.isAutoRecordingEnabled) }
                    Switch(
                        checked = isAutoEnabled,
                        onCheckedChange = { checked ->
                            isAutoEnabled = checked
                            scope.launch {
                                autoCoordinator?.setAutoRecordingEnabled(checked)
                            }
                        }
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Duration selector (demonstrates configurable segment duration)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Segment Duration:",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(10 to "10s Demo", 60 to "1m", 180 to "3m (Default)").forEach { (secs, label) ->
                            FilterChip(
                                selected = selectedDurationSeconds == secs,
                                onClick = {
                                    if (recordingState is RecordingState.Idle) {
                                        selectedDurationSeconds = secs
                                    }
                                },
                                label = { Text(label, fontSize = 11.sp) },
                                enabled = recordingState is RecordingState.Idle
                            )
                        }
                    }
                }

                // Status Message Box
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Finalized Segments List
                Text(
                    text = "Finalized MP4 Segments (${finalizedList.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(4.dp))

                if (finalizedList.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No segments finalized yet.\nStart recording and click 'Rotate Now' or wait ${selectedDurationSeconds}s.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(finalizedList) { seg ->
                            FinalizedSegmentCard(seg)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StateBadge(state: RecordingState) {
    val (label, bgColor, textColor) = when (state) {
        is RecordingState.Idle -> Triple("IDLE", Color.Gray.copy(alpha = 0.2f), Color.Gray)
        is RecordingState.Preparing -> Triple("PREPARING", Color(0xFFFFA000).copy(alpha = 0.2f), Color(0xFFFFA000))
        is RecordingState.Recording -> Triple("RECORDING", Color(0xFF4CAF50).copy(alpha = 0.2f), Color(0xFF4CAF50))
        is RecordingState.RotatingSegment -> Triple("ROTATING", Color(0xFF2196F3).copy(alpha = 0.2f), Color(0xFF2196F3))
        is RecordingState.Stopping -> Triple("STOPPING", Color(0xFFE91E63).copy(alpha = 0.2f), Color(0xFFE91E63))
        is RecordingState.Error -> Triple("ERROR", Color.Red.copy(alpha = 0.2f), Color.Red)
        is RecordingState.RecoveryRequired -> Triple("RECOVERY", Color.Red.copy(alpha = 0.2f), Color.Red)
    }

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(12.dp)
    ) {
        Text(
            text = label,
            color = textColor,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun HudRecordingIndicator(state: RecordingState) {
    when (state) {
        is RecordingState.Recording -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color.Red)
                )
                Text("REC", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
        is RecordingState.RotatingSegment -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(Color.Cyan)
                )
                Text("ROTATING...", color = Color.Cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
        else -> {
            Text("STANDBY", color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
        }
    }
}

@Composable
fun FinalizedSegmentCard(segment: VideoSegment) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Segment #${segment.sequenceNumber}",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyMedium
                )
                Surface(
                    color = Color(0xFF4CAF50).copy(alpha = 0.15f),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = "MP4 FINALIZED",
                        color = Color(0xFF2E7D32),
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(segment.startTimestampUtc))
            val sizeMb = String.format(Locale.US, "%.2f MB", segment.fileSizeBytes / (1024.0 * 1024.0))
            val durSec = segment.durationMs / 1000

            Text(
                text = "Time: $timeStr | Duration: ${durSec}s | Size: $sizeMb",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            segment.mediaLocation?.let { path ->
                Text(
                    text = File(path).name,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}
