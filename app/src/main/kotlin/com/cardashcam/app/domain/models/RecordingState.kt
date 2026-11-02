package com.cardashcam.app.domain.models

/**
 * Explicit, mutually exclusive recording lifecycle states.
 * Guarantees that the UI never displays "Recording" unless the hardware pipeline is actively capturing.
 */
sealed interface RecordingState {

    /**
     * No active session. Camera may be off or in passive preview.
     */
    data object Idle : RecordingState

    /**
     * Session requested; validating prerequisites, storage check, starting foreground service.
     */
    data class Preparing(
        val session: RecordingSession,
        val trigger: RecordingTrigger
    ) : RecordingState

    /**
     * Active video encoding. Camera and encoder are streaming frames to the active segment.
     */
    data class Recording(
        val session: RecordingSession,
        val activeSegment: VideoSegment
    ) : RecordingState

    /**
     * Continuous rotation: active segment is closing, next segment is being prepared.
     */
    data class RotatingSegment(
        val session: RecordingSession,
        val finalizingSegment: VideoSegment,
        val nextSequenceNumber: Int
    ) : RecordingState

    /**
     * Active session stopping; muxer flushing, trailing moov atom writing, Room metadata committing.
     */
    data class Stopping(
        val session: RecordingSession,
        val finalizingSegment: VideoSegment?,
        val reason: StopReason
    ) : RecordingState

    /**
     * Recording halted due to external failure, thermal cutoff, or unrecoverable error.
     */
    data class Error(
        val previousSession: RecordingSession?,
        val error: RecordingError,
        val isRecoverable: Boolean = true
    ) : RecordingState

    /**
     * Cold startup reconciliation detected unfinished/orphaned segments requiring cleanup before recording.
     */
    data class RecoveryRequired(
        val orphanedSessionId: String,
        val reason: String
    ) : RecordingState
}

/**
 * Cause for requesting recording termination.
 */
enum class StopReason {
    USER_REQUESTED,
    POWER_DISCONNECTED,
    STORAGE_EXHAUSTED,
    THERMAL_CRITICAL,
    CAMERA_DISCONNECTED,
    ENCODER_FAILURE,
    SYSTEM_INTERRUPTED
}
