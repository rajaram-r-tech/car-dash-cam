package com.cardashcam.app.ui.library

import com.cardashcam.app.domain.models.SegmentStatus
import com.cardashcam.app.domain.models.VideoSegment

/**
 * Filter tabs available in the Video Library.
 */
enum class LibraryFilterMode {
    ALL,
    PROTECTED_ONLY
}

/**
 * UI presentation model for an individual dashcam recording item.
 */
data class RecordingItemUiModel(
    val id: String,
    val sessionId: String,
    val sequenceNumber: Int,
    val filename: String,
    val formattedDate: String,
    val formattedDuration: String,
    val formattedFileSize: String,
    val resolution: String,
    val isProtected: Boolean,
    val isPlayable: Boolean,
    val status: SegmentStatus,
    val mediaLocation: String,
    val rawSegment: VideoSegment
)

/**
 * Immutable UI state for the Video Library screen.
 */
data class VideoLibraryUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val filterMode: LibraryFilterMode = LibraryFilterMode.ALL,
    val recordings: List<RecordingItemUiModel> = emptyList(),
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val deleteConfirmationItem: RecordingItemUiModel? = null,
    val deleteProtectedConfirmationItem: RecordingItemUiModel? = null,
    val policyAlertMessage: String? = null,
    val totalManagedBytesFormatted: String = "0 MB",
    val selectedRecordingForPlayback: RecordingItemUiModel? = null
) {
    val filteredRecordings: List<RecordingItemUiModel>
        get() = when (filterMode) {
            LibraryFilterMode.ALL -> recordings
            LibraryFilterMode.PROTECTED_ONLY -> recordings.filter { it.isProtected }
        }

    val isEmpty: Boolean
        get() = !isLoading && filteredRecordings.isEmpty()

    val protectedCount: Int
        get() = recordings.count { it.isProtected }
}
