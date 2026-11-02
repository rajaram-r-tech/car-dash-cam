package com.cardashcam.app.domain.models

/**
 * Commands and asynchronous hardware callbacks evaluated by the RecordingStateMachine.
 */
sealed interface RecordingEvent {

    /**
     * User or power automation requests recording to start.
     */
    data class StartCommand(
        val sessionId: String,
        val trigger: RecordingTrigger,
        val configuration: RecordingConfiguration,
        val timestampUtc: Long
    ) : RecordingEvent

    /**
     * Hardware capture pipeline successfully initialized and first frame ready.
     */
    data class PipelineReady(
        val sessionId: String,
        val initialSegment: VideoSegment
    ) : RecordingEvent

    /**
     * Camera or encoder initialization failed during preparation.
     */
    data class InitializationFailed(
        val sessionId: String,
        val error: RecordingError
    ) : RecordingEvent

    /**
     * Command to begin segment rotation (segment duration timer or explicit rotation).
     */
    data class RotateSegmentCommand(
        val sessionId: String
    ) : RecordingEvent

    /**
     * Next segment created and actively recording; prior segment finalized.
     */
    data class SegmentRotated(
        val sessionId: String,
        val nextSegment: VideoSegment,
        val finalizedSegment: VideoSegment
    ) : RecordingEvent

    /**
     * Request to stop the active recording session.
     */
    data class StopCommand(
        val reason: StopReason,
        val timestampUtc: Long
    ) : RecordingEvent

    /**
     * Muxer closed and final segment successfully published.
     */
    data class FinalizationCompleted(
        val sessionId: String
    ) : RecordingEvent

    /**
     * Unrecoverable error reported during active recording (camera contention, encoder crash).
     */
    data class FailureOccurred(
        val sessionId: String?,
        val error: RecordingError
    ) : RecordingEvent

    /**
     * Acknowledge/clear error state back to Idle.
     */
    data object AcknowledgeError : RecordingEvent

    /**
     * Startup reconciliation finished recovering orphaned media.
     */
    data class RecoveryCompleted(
        val recoveredSessionId: String
    ) : RecordingEvent
}
