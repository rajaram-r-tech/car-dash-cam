package com.cardashcam.app.domain.contracts

import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.*
import kotlinx.coroutines.flow.StateFlow

/**
 * Primary domain orchestrator for dashcam recording operations.
 * Exposes an observable, immutable StateFlow of RecordingState.
 */
interface RecordingController {
    val state: StateFlow<RecordingState>
    val activeSession: RecordingSession?

    suspend fun startRecording(
        trigger: RecordingTrigger,
        configuration: RecordingConfiguration
    ): AppResult<RecordingSession>

    suspend fun stopRecording(
        reason: StopReason
    ): AppResult<Unit>

    suspend fun rotateSegment(): AppResult<Unit>

    suspend fun protectActiveSegment(): AppResult<Unit>

    suspend fun handlePipelineEvent(event: RecordingEvent): AppResult<Unit>

    suspend fun acknowledgeError(): AppResult<Unit>
}
