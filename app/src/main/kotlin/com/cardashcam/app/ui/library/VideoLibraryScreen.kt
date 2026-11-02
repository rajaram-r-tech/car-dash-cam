package com.cardashcam.app.ui.library

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cardashcam.app.data.local.database.DashCamDatabase
import com.cardashcam.app.data.local.repository.RoomRecordingMetadataRepository
import com.cardashcam.app.data.local.storage.ProductionRecordingStorageRepository
import com.cardashcam.app.recording.OutputFileManager
import com.cardashcam.app.service.RecordingForegroundService
import com.cardashcam.app.ui.player.VideoPlayerScreen
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoLibraryScreen(
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 1. Dependency wiring
    val thumbnailLoader = remember { AndroidThumbnailLoader() }

    val stateHolder = remember {
        val storageDir = File(context.filesDir, "demo_recordings")
        val db = DashCamDatabase.getInstance(context)
        val metadataRepo = RoomRecordingMetadataRepository(db.recordingSessionDao(), db.videoSegmentDao())
        val outputFileManager = OutputFileManager(storageDir)
        val storageRepo = ProductionRecordingStorageRepository(
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            storageDir = storageDir
        )

        VideoLibraryStateHolder(
            storageRepository = storageRepo,
            activeSegmentProvider = {
                val state = RecordingForegroundService.serviceState.value
                val activeSessionId = (state as? com.cardashcam.app.domain.models.RecordingState.Recording)?.session?.id
                activeSessionId?.let { setOf(it) } ?: emptySet()
            },
            activeSegmentProtector = {
                RecordingForegroundService.protectActiveSegment()
            },
            coroutineScope = scope
        )
    }

    val uiState by stateHolder.uiState.collectAsState()

    BackHandler {
        if (uiState.selectedRecordingForPlayback != null) {
            stateHolder.dismissPlayback()
        } else {
            onNavigateBack()
        }
    }

    // 2. Playback Overlay Mode
    uiState.selectedRecordingForPlayback?.let { recording ->
        VideoPlayerScreen(
            recording = recording,
            onNavigateBack = { stateHolder.dismissPlayback() }
        )
        return
    }

    // 3. Main Library Screen Scaffold
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Video Library",
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Storage: ${uiState.totalManagedBytesFormatted} • ${uiState.recordings.size} clips (${uiState.protectedCount} 🔒)",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Text("←", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    }
                },
                actions = {
                    // Manual Incident Action: Protect Recent Footage (10m lookback)
                    FilledTonalButton(
                        onClick = { stateHolder.protectRecentFootage(lookbackDurationMs = 10 * 60 * 1000L) },
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = Color(0xFFFBBF24).copy(alpha = 0.2f),
                            contentColor = Color(0xFFFBBF24)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text("🛡 Protect Recent", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    IconButton(onClick = { stateHolder.loadRecordings() }) {
                        Text("↻", color = Color(0xFF38BDF8), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF0F172A)
                )
            )
        },
        containerColor = Color(0xFF0F172A)
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Filter Tabs: All vs Protected Only
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = uiState.filterMode == LibraryFilterMode.ALL,
                    onClick = { stateHolder.setFilterMode(LibraryFilterMode.ALL) },
                    label = { Text("All (${uiState.recordings.size})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Color(0xFF38BDF8),
                        selectedLabelColor = Color.Black,
                        containerColor = Color(0xFF1E293B),
                        labelColor = Color(0xFFCBD5E1)
                    )
                )

                FilterChip(
                    selected = uiState.filterMode == LibraryFilterMode.PROTECTED_ONLY,
                    onClick = { stateHolder.setFilterMode(LibraryFilterMode.PROTECTED_ONLY) },
                    label = { Text("🔒 Protected (${uiState.protectedCount})") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Color(0xFFFBBF24),
                        selectedLabelColor = Color.Black,
                        containerColor = Color(0xFF1E293B),
                        labelColor = Color(0xFFCBD5E1)
                    )
                )
            }

            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    uiState.isLoading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = Color(0xFF38BDF8))
                        }
                    }

                    uiState.isEmpty -> {
                        EmptyLibraryView(
                            isFiltered = uiState.filterMode == LibraryFilterMode.PROTECTED_ONLY,
                            onRefresh = { stateHolder.loadRecordings() }
                        )
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(uiState.filteredRecordings, key = { it.id }) { item ->
                                RecordingCard(
                                    item = item,
                                    thumbnailLoader = thumbnailLoader,
                                    onPlayClick = { stateHolder.selectRecordingForPlayback(item) },
                                    onToggleProtection = { stateHolder.toggleProtection(item) },
                                    onDeleteClick = { stateHolder.requestDelete(item) }
                                )
                            }
                        }
                    }
                }

                // Status Toast / Snackbar
                uiState.statusMessage?.let { msg ->
                    Snackbar(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(16.dp),
                        action = {
                            TextButton(onClick = { stateHolder.dismissStatusMessage() }) {
                                Text("OK", color = Color(0xFF38BDF8))
                            }
                        },
                        containerColor = Color(0xFF1E293B),
                        contentColor = Color(0xFF38BDF8)
                    ) {
                        Text(msg)
                    }
                }

                // Error Snackbar
                uiState.errorMessage?.let { errorMsg ->
                    Snackbar(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(16.dp),
                        action = {
                            TextButton(onClick = { stateHolder.loadRecordings() }) {
                                Text("Retry", color = Color(0xFF38BDF8))
                            }
                        },
                        containerColor = Color(0xFF1E293B),
                        contentColor = Color(0xFFF87171)
                    ) {
                        Text(errorMsg)
                    }
                }
            }
        }
    }

    // 4. Standard Delete Confirmation Dialog
    uiState.deleteConfirmationItem?.let { item ->
        AlertDialog(
            onDismissRequest = { stateHolder.dismissDeleteConfirmation() },
            title = {
                Text("Delete Recording?", fontWeight = FontWeight.Bold, color = Color.White)
            },
            text = {
                Text(
                    text = "Are you sure you want to delete '${item.filename}'?\n\nThis will permanently remove the video from device storage.",
                    color = Color(0xFFCBD5E1)
                )
            },
            confirmButton = {
                Button(
                    onClick = { stateHolder.confirmDelete() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                ) {
                    Text("Delete Permanently", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { stateHolder.dismissDeleteConfirmation() }) {
                    Text("Cancel", color = Color(0xFF94A3B8))
                }
            },
            containerColor = Color(0xFF1E293B)
        )
    }

    // 5. Protected Deletion Explicit Confirmation Dialog (FR-07)
    uiState.deleteProtectedConfirmationItem?.let { item ->
        AlertDialog(
            onDismissRequest = { stateHolder.dismissDeleteProtectedConfirmation() },
            title = {
                Text("Delete Protected Recording?", fontWeight = FontWeight.Bold, color = Color(0xFFF87171))
            },
            text = {
                Text(
                    text = "This recording is PROTECTED from automatic loop deletion.\n\nDeleting it now will permanently remove '${item.filename}' from device storage despite its protected status. Are you sure?",
                    color = Color(0xFFCBD5E1)
                )
            },
            confirmButton = {
                Button(
                    onClick = { stateHolder.confirmDeleteProtected() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                ) {
                    Text("Delete Protected Clip", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { stateHolder.dismissDeleteProtectedConfirmation() }) {
                    Text("Keep Protected", color = Color(0xFF94A3B8))
                }
            },
            containerColor = Color(0xFF1E293B)
        )
    }

    // 6. Policy Alert Dialog (Active Segment Deletion Prevention)
    uiState.policyAlertMessage?.let { alertMsg ->
        AlertDialog(
            onDismissRequest = { stateHolder.dismissPolicyAlert() },
            title = {
                Text("Action Prohibited", fontWeight = FontWeight.Bold, color = Color(0xFFFBBF24))
            },
            text = {
                Text(alertMsg, color = Color(0xFFCBD5E1))
            },
            confirmButton = {
                Button(
                    onClick = { stateHolder.dismissPolicyAlert() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8))
                ) {
                    Text("Understood", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            },
            containerColor = Color(0xFF1E293B)
        )
    }
}

@Composable
private fun RecordingCard(
    item: RecordingItemUiModel,
    thumbnailLoader: ThumbnailLoader,
    onPlayClick: () -> Unit,
    onToggleProtection: () -> Unit,
    onDeleteClick: () -> Unit
) {
    var thumbnail by remember(item.mediaLocation) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(item.mediaLocation) {
        thumbnail = thumbnailLoader.loadThumbnail(item.mediaLocation)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onPlayClick() }
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Thumbnail preview
                Box(
                    modifier = Modifier
                        .size(width = 110.dp, height = 75.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0F172A)),
                    contentAlignment = Alignment.Center
                ) {
                    if (thumbnail != null) {
                        Image(
                            bitmap = thumbnail!!.asImageBitmap(),
                            contentDescription = item.filename,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("🎬", fontSize = 28.sp)
                    }

                    // Duration Badge on bottom-right of thumbnail
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = item.formattedDuration,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                // Metadata Details
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.filename,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.formattedDate,
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    // Badges Row
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BadgePill(text = item.resolution, color = Color(0xFF38BDF8))
                        BadgePill(text = item.formattedFileSize, color = Color(0xFFCBD5E1))

                        if (item.isProtected) {
                            BadgePill(text = "🔒 PROTECTED", color = Color(0xFFFBBF24))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = Color(0xFF334155), thickness = 0.5.dp)
            Spacer(modifier = Modifier.height(6.dp))

            // Action Buttons Row (Play, Lock/Unlock, Delete)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Play Button
                Button(
                    onClick = onPlayClick,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8)),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Text("▶ PLAY", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Protection Toggle Button
                    IconButton(
                        onClick = onToggleProtection,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Text(
                            text = if (item.isProtected) "🔒" else "🔓",
                            fontSize = 18.sp
                        )
                    }

                    // Delete Button
                    IconButton(
                        onClick = onDeleteClick,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Text("🗑", fontSize = 18.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun BadgePill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.15f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun EmptyLibraryView(isFiltered: Boolean, onRefresh: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(if (isFiltered) "🔒" else "📹", fontSize = 56.sp)
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = if (isFiltered) "No Protected Footage" else "No Dashcam Recordings Yet",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (isFiltered)
                    "You haven't protected any clips yet. Tap the lock icon on a clip or use 'Protect Recent' to safeguard footage from automatic deletion."
                else
                    "Finalized video segments will automatically appear here once recorded on the road.",
                color = Color(0xFF94A3B8),
                fontSize = 14.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onRefresh,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8))
            ) {
                Text("Check for Files", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }
    }
}
