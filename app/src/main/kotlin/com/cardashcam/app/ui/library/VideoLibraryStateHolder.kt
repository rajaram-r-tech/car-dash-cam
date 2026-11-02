package com.cardashcam.app.ui.library

import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.storage.RecordingStorageRepository
import com.cardashcam.app.domain.models.RecordingSession
import com.cardashcam.app.domain.models.SegmentStatus
import com.cardashcam.app.domain.models.VideoResolution
import com.cardashcam.app.domain.models.VideoSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * State holder managing business logic for the offline Video Library screen.
 * Coordinates with [RecordingStorageRepository], enforces deletion rules, and
 * prevents accidental removal of active or protected footage while enabling
 * explicit manual deletion of protected clips (FR-07) and Lookback protection (FR-03).
 */
class VideoLibraryStateHolder(
    private val storageRepository: RecordingStorageRepository,
    private val activeSegmentProvider: () -> Set<String> = { emptySet() },
    private val activeSegmentProtector: (() -> Boolean)? = null,
    private val coroutineScope: CoroutineScope,
    private val fileChecker: (String) -> Boolean = { File(it).exists() }
) {

    private val _uiState = MutableStateFlow(VideoLibraryUiState())
    val uiState: StateFlow<VideoLibraryUiState> = _uiState.asStateFlow()

    private val sessionCache = mutableMapOf<String, RecordingSession?>()

    init {
        loadRecordings()
    }

    fun setFilterMode(mode: LibraryFilterMode) {
        _uiState.update { it.copy(filterMode = mode) }
    }

    fun loadRecordings() {
        coroutineScope.launch {
            _uiState.update { current ->
                if (current.recordings.isEmpty()) {
                    current.copy(isLoading = true, errorMessage = null)
                } else {
                    current.copy(isRefreshing = true, errorMessage = null)
                }
            }

            when (val result = storageRepository.getRecordings()) {
                is AppResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isRefreshing = false,
                            errorMessage = "Failed to load recordings: ${result.error.message}"
                        )
                    }
                }
                is AppResult.Success -> {
                    val segments = result.data
                    val uiModels = processSegments(segments)

                    val managedBytesFormatted = when (val metricsRes = storageRepository.getStorageMetrics()) {
                        is AppResult.Success -> formatBytes(metricsRes.data.totalManagedBytes)
                        is AppResult.Failure -> "0 MB"
                    }

                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isRefreshing = false,
                            recordings = uiModels,
                            totalManagedBytesFormatted = managedBytesFormatted,
                            errorMessage = null
                        )
                    }
                }
            }
        }
    }

    private suspend fun processSegments(segments: List<VideoSegment>): List<RecordingItemUiModel> {
        val dateFormat = SimpleDateFormat("MMM d, yyyy  HH:mm:ss", Locale.getDefault())

        return segments
            // Filter 1: Exclude incomplete, in-progress, or finalizing files
            .filter { it.status == SegmentStatus.COMPLETED || it.status == SegmentStatus.RECOVERED }
            // Filter 2: Exclude records whose media files are missing on disk
            .filter { segment ->
                val path = segment.mediaLocation
                !path.isNullOrEmpty() && fileChecker(path)
            }
            // Sort by start timestamp descending (most recent first)
            .sortedByDescending { it.startTimestampUtc }
            .map { segment ->
                val file = File(segment.mediaLocation ?: "")
                val resolutionStr = getResolutionForSession(segment.sessionId)
                val durationFormatted = formatDuration(segment.durationMs)
                val sizeFormatted = formatBytes(if (segment.fileSizeBytes > 0) segment.fileSizeBytes else file.length())
                val dateFormatted = dateFormat.format(Date(segment.startTimestampUtc))

                RecordingItemUiModel(
                    id = segment.id,
                    sessionId = segment.sessionId,
                    sequenceNumber = segment.sequenceNumber,
                    filename = file.name,
                    formattedDate = dateFormatted,
                    formattedDuration = durationFormatted,
                    formattedFileSize = sizeFormatted,
                    resolution = resolutionStr,
                    isProtected = segment.isProtected,
                    isPlayable = file.exists() && file.length() > 0,
                    status = segment.status,
                    mediaLocation = segment.mediaLocation ?: file.absolutePath,
                    rawSegment = segment
                )
            }
    }

    private suspend fun getResolutionForSession(sessionId: String): String {
        if (!sessionCache.containsKey(sessionId)) {
            val session = when (val res = storageRepository.getSession(sessionId)) {
                is AppResult.Success -> res.data
                is AppResult.Failure -> null
            }
            sessionCache[sessionId] = session
        }
        val session = sessionCache[sessionId]
        return when (session?.configuration?.resolution) {
            VideoResolution.R_1080P -> "1080p"
            VideoResolution.R_720P -> "720p"
            null -> "HD"
        }
    }

    fun requestDelete(item: RecordingItemUiModel) {
        // Invariant 1: Active recording segment cannot be deleted
        val activeIds = activeSegmentProvider()
        if (item.id in activeIds || item.status == SegmentStatus.IN_PROGRESS || item.status == SegmentStatus.FINALIZING) {
            _uiState.update {
                it.copy(
                    policyAlertMessage = "Cannot delete a recording that is currently active or in progress.",
                    deleteConfirmationItem = null,
                    deleteProtectedConfirmationItem = null
                )
            }
            return
        }

        // Invariant 2: Explicit deletion confirmation for protected footage (FR-07)
        if (item.isProtected) {
            _uiState.update {
                it.copy(
                    deleteProtectedConfirmationItem = item,
                    deleteConfirmationItem = null
                )
            }
            return
        }

        // Standard unprotected confirmation
        _uiState.update { it.copy(deleteConfirmationItem = item, deleteProtectedConfirmationItem = null) }
    }

    fun dismissDeleteConfirmation() {
        _uiState.update { it.copy(deleteConfirmationItem = null) }
    }

    fun dismissDeleteProtectedConfirmation() {
        _uiState.update { it.copy(deleteProtectedConfirmationItem = null) }
    }

    fun dismissPolicyAlert() {
        _uiState.update { it.copy(policyAlertMessage = null) }
    }

    fun dismissStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun confirmDelete() {
        val target = _uiState.value.deleteConfirmationItem ?: return
        coroutineScope.launch {
            val activeIds = activeSegmentProvider()
            when (val deleteResult = storageRepository.deleteSegment(target.id, activeIds, allowProtected = false)) {
                is AppResult.Success -> {
                    _uiState.update { it.copy(deleteConfirmationItem = null) }
                    loadRecordings()
                }
                is AppResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            deleteConfirmationItem = null,
                            errorMessage = "Deletion failed: ${deleteResult.error.message}"
                        )
                    }
                }
            }
        }
    }

    fun confirmDeleteProtected() {
        val target = _uiState.value.deleteProtectedConfirmationItem ?: return
        coroutineScope.launch {
            val activeIds = activeSegmentProvider()
            when (val deleteResult = storageRepository.deleteSegment(target.id, activeIds, allowProtected = true)) {
                is AppResult.Success -> {
                    _uiState.update { it.copy(deleteProtectedConfirmationItem = null) }
                    loadRecordings()
                }
                is AppResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            deleteProtectedConfirmationItem = null,
                            errorMessage = "Deletion failed: ${deleteResult.error.message}"
                        )
                    }
                }
            }
        }
    }

    fun toggleProtection(item: RecordingItemUiModel) {
        coroutineScope.launch {
            val newStatus = !item.isProtected
            when (val result = storageRepository.markProtected(item.id, newStatus)) {
                is AppResult.Success -> {
                    loadRecordings()
                }
                is AppResult.Failure -> {
                    _uiState.update {
                        it.copy(errorMessage = "Failed to update protection status: ${result.error.message}")
                    }
                }
            }
        }
    }

    fun protectRecentFootage(lookbackDurationMs: Long = 10 * 60 * 1000L) {
        coroutineScope.launch {
            when (val result = storageRepository.protectRecentFootage(lookbackDurationMs, activeSegmentProtector)) {
                is AppResult.Success -> {
                    val count = result.data.protectedCount
                    val activeNote = if (result.data.activeSegmentProtected) " (including active recording)" else ""
                    _uiState.update {
                        it.copy(
                            statusMessage = if (count > 0 || result.data.activeSegmentProtected) {
                                "Protected $count recent recording(s)$activeNote."
                            } else {
                                "No recordings found within recent lookback window."
                            }
                        )
                    }
                    loadRecordings()
                }
                is AppResult.Failure -> {
                    _uiState.update {
                        it.copy(errorMessage = "Failed to protect recent footage: ${result.error.message}")
                    }
                }
            }
        }
    }

    fun selectRecordingForPlayback(item: RecordingItemUiModel) {
        if (!fileChecker(item.mediaLocation)) {
            _uiState.update {
                it.copy(errorMessage = "The selected recording file (${item.filename}) is missing or unavailable.")
            }
            return
        }
        _uiState.update { it.copy(selectedRecordingForPlayback = item) }
    }

    fun dismissPlayback() {
        _uiState.update { it.copy(selectedRecordingForPlayback = null) }
    }

    private fun formatDuration(durationMs: Long): String {
        val totalSeconds = (durationMs / 1000).coerceAtLeast(0)
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 MB"
        val mb = bytes.toDouble() / (1024 * 1024)
        return if (mb >= 1024) {
            String.format(Locale.US, "%.2f GB", mb / 1024)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }
}
