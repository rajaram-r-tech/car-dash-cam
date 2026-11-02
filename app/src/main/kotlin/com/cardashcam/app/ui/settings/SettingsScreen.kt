package com.cardashcam.app.ui.settings

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.cardashcam.app.data.local.database.DashCamDatabase
import com.cardashcam.app.data.local.repository.RoomRecordingMetadataRepository
import com.cardashcam.app.data.local.settings.SharedPreferencesSettingsRepository
import com.cardashcam.app.domain.models.VideoResolution
import com.cardashcam.app.domain.settings.DashCamSettings
import com.cardashcam.app.service.RecordingForegroundService
import com.cardashcam.app.storage.AndroidStorageMonitor
import com.cardashcam.app.ui.theme.AccentBlue
import com.cardashcam.app.ui.theme.SuccessGreen
import com.cardashcam.app.ui.theme.WarningAmber
import java.io.File

/**
 * Settings and Configuration screen for the Android Car Dashcam.
 * Provides automotive-friendly configuration controls for video recording quality,
 * segment duration, loop recording retention quotas, power automation, and audio capture.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Handled reactively
    }

    val stateHolder = remember {
        val storageDir = File(context.filesDir, "demo_recordings")
        val settingsRepo = SharedPreferencesSettingsRepository(context)
        val db = DashCamDatabase.getInstance(context)
        val metadataRepo = RoomRecordingMetadataRepository(
            db.recordingSessionDao(),
            db.videoSegmentDao()
        )
        val storageMonitor = AndroidStorageMonitor(storageDir)

        SettingsStateHolder(
            settingsRepository = settingsRepo,
            recordingStateFlow = RecordingForegroundService.serviceState,
            storageDirectory = storageDir,
            storageMonitor = storageMonitor,
            metadataRepository = metadataRepo,
            permissionChecker = { perm ->
                ContextCompat.checkSelfPermission(context, perm) == android.content.pm.PackageManager.PERMISSION_GRANTED
            },
            coroutineScope = coroutineScope
        )
    }

    // Keep microphone permission checked
    LaunchedEffect(Unit) {
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        stateHolder.updateMicrophonePermission(hasMic)
    }

    val uiState by stateHolder.uiState.collectAsState()
    val scrollState = rememberScrollState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Recording"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Active recording banner
            if (uiState.isRecordingActive) {
                Surface(
                    color = WarningAmber.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, WarningAmber.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = null,
                            tint = WarningAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Recording is currently active. Configuration changes will apply safely at the next segment boundary or recording session.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // User message snackbar/banner
            uiState.userMessage?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { stateHolder.dismissUserMessage() }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = msg,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "DISMISS",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = AccentBlue
                        )
                    }
                }
            }

            // 1. Video & Recording Section
            SettingsSectionHeader(title = "Video & Recording")

            // Resolution
            SettingsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Resolution", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(
                        "Higher resolutions capture finer detail like license plates but produce larger files.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = uiState.settings.resolution == VideoResolution.R_1080P,
                            onClick = { stateHolder.setResolution(VideoResolution.R_1080P) },
                            label = { Text("1080p FHD") }
                        )
                        FilterChip(
                            selected = uiState.settings.resolution == VideoResolution.R_720P,
                            onClick = { stateHolder.setResolution(VideoResolution.R_720P) },
                            label = { Text("720p HD") }
                        )
                    }
                }
            }

            // Frame Rate
            SettingsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Frame Rate", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(
                        "30 FPS is recommended for balanced motion clarity and storage efficiency.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DashCamSettings.SUPPORTED_FRAME_RATES.forEach { fps ->
                            FilterChip(
                                selected = uiState.settings.frameRate == fps,
                                onClick = { stateHolder.setFrameRate(fps) },
                                label = { Text("$fps FPS") }
                            )
                        }
                    }
                }
            }

            // Segment Duration
            SettingsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Segment Duration", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(
                        "Length of each continuous video file before rotation. Shorter segments minimize potential data loss.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DashCamSettings.SUPPORTED_SEGMENT_DURATIONS_MINUTES.forEach { mins ->
                            FilterChip(
                                selected = uiState.settings.segmentDurationMinutes == mins,
                                onClick = { stateHolder.setSegmentDurationMinutes(mins) },
                                label = { Text("${mins}m") }
                            )
                        }
                    }
                }
            }

            // Audio Recording Toggle
            SettingsCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Audio Recording", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(
                            if (uiState.settings.isAudioEnabled) {
                                if (uiState.hasMicrophonePermission) "Microphone active with video" else "Permission required to record audio"
                            } else {
                                "Audio disabled (video-only capture)"
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = uiState.settings.isAudioEnabled,
                        onCheckedChange = { enable ->
                            stateHolder.setAudioEnabled(enable) {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    )
                }
            }

            // 2. Storage & Retention Section
            SettingsSectionHeader(title = "Storage & Retention")

            // Loop Recording Toggle
            SettingsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Loop Recording", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Text(
                                if (uiState.settings.isLoopRecordingEnabled) {
                                    "Automatically evicts oldest unprotected clips when quota is reached."
                                } else {
                                    "Automatic deletion disabled. Recording will stop when storage is full."
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = uiState.settings.isLoopRecordingEnabled,
                            onCheckedChange = { stateHolder.setLoopRecordingEnabled(it) }
                        )
                    }
                }
            }

            // Max Storage Quota
            SettingsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Storage Quota", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(
                        "Maximum space reserved for dashcam footage on local storage.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DashCamSettings.SUPPORTED_STORAGE_QUOTAS_GB.forEach { gb ->
                            FilterChip(
                                selected = uiState.settings.maxStorageGigabytes == gb,
                                onClick = { stateHolder.setMaxStorageGigabytes(gb) },
                                label = { Text("$gb GB") }
                            )
                        }
                    }
                }
            }

            // Storage Details & Location
            SettingsCard {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Storage Status", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(uiState.formattedStorageUsage, fontSize = 12.sp, color = SuccessGreen)

                    uiState.storageUsage?.let { usage ->
                        Text(
                            "Total recordings: ${usage.totalSegmentsCount} (${usage.protectedSegmentsCount} protected)",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Storage location: ${uiState.storageDirectoryPath}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            }

            // 3. Power & Automation Section
            SettingsSectionHeader(title = "Power & Automation")

            // Auto-Recording Toggle
            SettingsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Automatic Recording", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Text(
                                "Starts recording when external charger connects. Subject to Android camera security restrictions.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = uiState.settings.isAutoRecordingEnabled,
                            onCheckedChange = { stateHolder.setAutoRecordingEnabled(it) }
                        )
                    }
                }
            }

            // Power Disconnect Grace Period
            SettingsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Disconnect Stop Delay", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(
                        "How long to continue recording after power is unplugged before stopping.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DashCamSettings.SUPPORTED_GRACE_PERIODS_SECONDS.forEach { sec ->
                            FilterChip(
                                selected = uiState.settings.disconnectGracePeriodSeconds == sec,
                                onClick = { stateHolder.setDisconnectGracePeriodSeconds(sec) },
                                label = { Text(if (sec == 0) "Immediate" else "${sec}s") }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Reset to defaults
            OutlinedButton(
                onClick = { stateHolder.requestResetDefaults() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("Reset All Settings to Defaults", color = MaterialTheme.colorScheme.error)
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    // Reset Confirmation Dialog
    if (uiState.showResetConfirmation) {
        AlertDialog(
            onDismissRequest = { stateHolder.dismissResetDefaults() },
            title = { Text("Reset All Settings?") },
            text = {
                Text("This will restore default resolution (1080p), segment duration (3 min), audio (off), and loop recording (enabled). Your recorded videos will not be deleted.")
            },
            confirmButton = {
                TextButton(onClick = { stateHolder.confirmResetDefaults() }) {
                    Text("Reset", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { stateHolder.dismissResetDefaults() }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title.uppercase(),
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        color = AccentBlue,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp)
    )
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
        content = content
    )
}
