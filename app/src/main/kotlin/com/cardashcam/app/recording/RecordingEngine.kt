package com.cardashcam.app.recording

import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.*
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Production recording engine interface coordinating camera capture,
 * hardware encoding, output integrity, and lifecycle state transitions.
 */
interface RecordingEngine {
    val state: StateFlow<RecordingState>
    val activeSession: RecordingSession?
    val activeSegment: VideoSegment?
    val lastFinalizedSegment: VideoSegment?
    val finalizedSegments: SharedFlow<VideoSegment>

    suspend fun startRecording(
        trigger: RecordingTrigger = RecordingTrigger.MANUAL,
        config: RecordingConfiguration = RecordingConfiguration()
    ): AppResult<RecordingSession>

    suspend fun rotateSegment(): AppResult<VideoSegment>

    suspend fun stopRecording(
        reason: StopReason = StopReason.USER_REQUESTED
    ): AppResult<VideoSegment?>

    suspend fun acknowledgeError(): AppResult<Unit>

    fun release()
}

/**
 * Adapts a RecordingEngine into the domain RecordingController contract.
 */
fun RecordingEngine.asRecordingController(): com.cardashcam.app.domain.contracts.RecordingController =
    object : com.cardashcam.app.domain.contracts.RecordingController {
        override val state: StateFlow<RecordingState>
            get() = this@asRecordingController.state

        override val activeSession: RecordingSession?
            get() = this@asRecordingController.activeSession

        override suspend fun startRecording(
            trigger: RecordingTrigger,
            configuration: RecordingConfiguration
        ): AppResult<RecordingSession> =
            this@asRecordingController.startRecording(trigger, configuration)

        override suspend fun stopRecording(reason: StopReason): AppResult<Unit> =
            when (val res = this@asRecordingController.stopRecording(reason)) {
                is AppResult.Success -> AppResult.Success(Unit)
                is AppResult.Failure -> res
            }

        override suspend fun rotateSegment(): AppResult<Unit> =
            when (val res = this@asRecordingController.rotateSegment()) {
                is AppResult.Success -> AppResult.Success(Unit)
                is AppResult.Failure -> res
            }

        override suspend fun protectActiveSegment(): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun handlePipelineEvent(event: RecordingEvent): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun acknowledgeError(): AppResult<Unit> =
            this@asRecordingController.acknowledgeError()
    }
