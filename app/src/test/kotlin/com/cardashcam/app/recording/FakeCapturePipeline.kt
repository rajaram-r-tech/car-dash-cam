package com.cardashcam.app.recording

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.RecordingConfiguration
import java.io.File

/**
 * Fake implementation of CapturePipeline for deterministic unit testing.
 */
class FakeCapturePipeline : CapturePipeline {
    var initializeResult: AppResult<Unit> = AppResult.Success(Unit)
    var startCaptureResult: AppResult<Unit> = AppResult.Success(Unit)
    var stopCaptureResult: AppResult<CaptureFinalizationResult>? = null
    var released: Boolean = false

    var recordedOutputFile: File? = null
    var activeSessionId: String? = null
    var errorCallback: ((String, AppError) -> Unit)? = null
    var onStartCaptureHook: (() -> Unit)? = null
    var onStopCaptureHook: (() -> Unit)? = null

    override suspend fun initialize(config: RecordingConfiguration): AppResult<Unit> {
        return initializeResult
    }

    override suspend fun startCapture(
        outputFile: File,
        sessionId: String,
        onError: ((sessionId: String, error: AppError) -> Unit)?
    ): AppResult<Unit> {
        recordedOutputFile = outputFile
        activeSessionId = sessionId
        errorCallback = onError
        onStartCaptureHook?.invoke()
        return startCaptureResult
    }

    override suspend fun stopCapture(): AppResult<CaptureFinalizationResult> {
        val hook = onStopCaptureHook
        onStopCaptureHook = null
        hook?.invoke()
        return stopCaptureResult ?: AppResult.Success(
            CaptureFinalizationResult(
                file = recordedOutputFile ?: File("test.mp4"),
                fileSizeBytes = recordedOutputFile?.length() ?: 1024L,
                durationMs = 0L,
                isSuccessful = true
            )
        )
    }

    override fun release() {
        released = true
    }

    fun triggerAsyncError(sessionId: String, error: AppError) {
        errorCallback?.invoke(sessionId, error)
    }
}
