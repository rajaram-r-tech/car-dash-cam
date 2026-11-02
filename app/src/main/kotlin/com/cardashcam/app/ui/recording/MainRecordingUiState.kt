package com.cardashcam.app.ui.recording

import com.cardashcam.app.domain.models.RecordingSession
import com.cardashcam.app.domain.models.RecordingState
import com.cardashcam.app.domain.models.VideoSegment
import com.cardashcam.app.domain.power.AutoRecordingState
import com.cardashcam.app.storage.StorageStatus
import java.util.Locale

/**
 * Immutable UI state model for the main dashcam recording screen.
 */
data class MainRecordingUiState(
    val recordingState: RecordingState = RecordingState.Idle,
    val hasCameraPermission: Boolean = false,
    val activeSession: RecordingSession? = null,
    val activeSegment: VideoSegment? = null,
    val elapsedDurationMs: Long = 0L,
    val storageStatus: StorageStatus = StorageStatus(
        availableBytes = 0L,
        totalBytes = 0L,
        isLowStorage = false,
        isStorageCritical = false
    ),
    val autoRecordingState: AutoRecordingState = AutoRecordingState(),
    val userFeedbackMessage: String? = null,
    val isActionInProgress: Boolean = false
) {
    val isIdle: Boolean get() = recordingState is RecordingState.Idle
    val isPreparing: Boolean get() = recordingState is RecordingState.Preparing
    val isRecording: Boolean get() = recordingState is RecordingState.Recording
    val isRotating: Boolean get() = recordingState is RecordingState.RotatingSegment
    val isStopping: Boolean get() = recordingState is RecordingState.Stopping
    val isError: Boolean get() = recordingState is RecordingState.Error

    /**
     * Formats the elapsed duration into MM:SS or HH:MM:SS format using monotonic time.
     */
    fun formattedDuration(): String {
        val totalSeconds = (elapsedDurationMs / 1000).coerceAtLeast(0)
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }
}
