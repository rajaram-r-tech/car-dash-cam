package com.cardashcam.app.recording

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.RecordingConfiguration
import java.io.File

/**
 * Result of stopping and finalizing a hardware capture output file.
 */
data class CaptureFinalizationResult(
    val file: File,
    val fileSizeBytes: Long,
    val durationMs: Long,
    val isSuccessful: Boolean,
    val failureDetail: String? = null
)

/**
 * Hardware abstraction boundary isolating camera and video encoder operations
 * from the recording engine and domain orchestration logic.
 */
interface CapturePipeline {
    suspend fun initialize(config: RecordingConfiguration): AppResult<Unit>
    suspend fun startCapture(
        outputFile: File,
        sessionId: String,
        onError: ((sessionId: String, error: AppError) -> Unit)? = null
    ): AppResult<Unit>
    suspend fun stopCapture(): AppResult<CaptureFinalizationResult>
    fun release()
}
