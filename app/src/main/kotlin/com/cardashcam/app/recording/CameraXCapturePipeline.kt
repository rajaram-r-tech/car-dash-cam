package com.cardashcam.app.recording

import android.content.Context
import android.util.Log
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.RecordingConfiguration
import com.cardashcam.app.domain.models.VideoResolution
import com.cardashcam.app.poc.TimestampSurfaceProcessor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * Production implementation of CapturePipeline using CameraX VideoCapture + Hardware Encoder
 * and OpenGL ES 2.0 burned-in frame overlays.
 */
class CameraXCapturePipeline(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: androidx.camera.view.PreviewView? = null
) : CapturePipeline {

    companion object {
        private const val TAG = "CameraXCapturePipeline"
    }

    private val mainExecutor: Executor = ContextCompat.getMainExecutor(context)
    private var cameraProvider: ProcessCameraProvider? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var timestampProcessor: TimestampSurfaceProcessor? = null
    private var previewUseCase: Preview? = null
    private var activeOutputFile: File? = null
    private var activeFinalizeDeferred: CompletableDeferred<CaptureFinalizationResult>? = null
    private var activeConfig: RecordingConfiguration = RecordingConfiguration()

    fun attachPreview(pv: androidx.camera.view.PreviewView) {
        try {
            previewUseCase?.setSurfaceProvider(pv.surfaceProvider)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to attach preview surface provider: ${e.message}")
        }
    }

    fun detachPreview() {
        try {
            previewUseCase?.setSurfaceProvider(null)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to detach preview surface provider: ${e.message}")
        }
    }

    override suspend fun initialize(config: RecordingConfiguration): AppResult<Unit> = withContext(Dispatchers.Main) {
        activeConfig = config
        val providerResult = getCameraProvider()
        if (providerResult is AppResult.Failure) {
            return@withContext providerResult
        }
        val provider = (providerResult as AppResult.Success).data
        cameraProvider = provider

        try {
            provider.unbindAll()

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            val qualityList = when (config.resolution) {
                VideoResolution.R_1080P -> listOf(Quality.FHD, Quality.HD)
                VideoResolution.R_720P -> listOf(Quality.HD, Quality.SD)
            }
            val qualitySelector = QualitySelector.fromOrderedList(
                qualityList,
                FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
            )

            val recorder = Recorder.Builder()
                .setQualitySelector(qualitySelector)
                .setExecutor(mainExecutor)
                .build()

            val vc = VideoCapture.withOutput(recorder)
            videoCapture = vc

            timestampProcessor = TimestampSurfaceProcessor()
            val effect = timestampProcessor?.createCameraEffect()

            val useCaseGroupBuilder = UseCaseGroup.Builder()
                .addUseCase(vc)

            if (previewView != null) {
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                previewUseCase = preview
                useCaseGroupBuilder.addUseCase(preview)
            }

            try {
                if (effect != null) {
                    useCaseGroupBuilder.addEffect(effect)
                }
                provider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    useCaseGroupBuilder.build()
                )
            } catch (effectError: Exception) {
                Log.w(TAG, "Binding with effect failed (${effectError.message}), falling back to direct video capture")
                provider.unbindAll()
                val fallbackGroup = UseCaseGroup.Builder().addUseCase(vc)
                previewUseCase?.let { fallbackGroup.addUseCase(it) }
                provider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    fallbackGroup.build()
                )
            }
            AppResult.Success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Initialization failed: ${e.message}", e)
            AppResult.Failure(AppError.HardwareUnavailable("Failed to bind camera use cases: ${e.message}"))
        }
    }

    override suspend fun startCapture(
        outputFile: File,
        sessionId: String,
        onError: ((sessionId: String, error: AppError) -> Unit)?
    ): AppResult<Unit> = withContext(Dispatchers.Main) {
        val vc = videoCapture ?: return@withContext AppResult.Failure(
            AppError.HardwareUnavailable("VideoCapture not initialized")
        )

        val fileOutputOptions = FileOutputOptions.Builder(outputFile).build()
        val startDeferred = CompletableDeferred<AppResult<Unit>>()
        val finalizeDeferred = CompletableDeferred<CaptureFinalizationResult>()
        activeFinalizeDeferred = finalizeDeferred
        activeOutputFile = outputFile
        val captureStartTime = System.currentTimeMillis()

        try {
            val pendingRecording = vc.output.prepareRecording(context, fileOutputOptions)

            // Audio support: Enable only if configured AND RECORD_AUDIO permission is granted
            if (activeConfig.isAudioEnabled) {
                val hasAudioPermission = ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.RECORD_AUDIO
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED

                if (hasAudioPermission) {
                    pendingRecording.withAudioEnabled()
                } else {
                    Log.w(TAG, "Audio recording requested but RECORD_AUDIO permission not granted; falling back to video-only")
                }
            }

            activeRecording = pendingRecording.start(mainExecutor) { recordEvent ->
                when (recordEvent) {
                    is VideoRecordEvent.Start -> {
                        if (!startDeferred.isCompleted) {
                            startDeferred.complete(AppResult.Success(Unit))
                        }
                    }
                    is VideoRecordEvent.Finalize -> {
                        val finalLength = outputFile.length()
                        val isClean = !recordEvent.hasError() && outputFile.exists() && finalLength > 0
                        val duration = (recordEvent.recordingStats.recordedDurationNanos / 1_000_000L).let {
                            if (it > 0) it else (System.currentTimeMillis() - captureStartTime)
                        }
                        val capResult = CaptureFinalizationResult(
                            file = outputFile,
                            fileSizeBytes = finalLength,
                            durationMs = duration,
                            isSuccessful = isClean,
                            failureDetail = if (!isClean) "Finalize error code: ${recordEvent.error}" else null
                        )
                        if (!finalizeDeferred.isCompleted) {
                            finalizeDeferred.complete(capResult)
                        }

                        if (recordEvent.hasError()) {
                            if (!startDeferred.isCompleted) {
                                startDeferred.complete(
                                    AppResult.Failure(AppError.HardwareUnavailable("Encoder start error code: ${recordEvent.error}"))
                                )
                            } else {
                                onError?.invoke(
                                    sessionId,
                                    AppError.HardwareUnavailable("Encoder error during recording: ${recordEvent.error}")
                                )
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            return@withContext AppResult.Failure(AppError.HardwareUnavailable("Failed to start recording: ${e.message}"))
        }

        val result = kotlinx.coroutines.withTimeoutOrNull(8000L) {
            startDeferred.await()
        }

        if (result == null) {
            Log.e(TAG, "Timed out waiting for encoder to start")
            try {
                activeRecording?.stop()
            } catch (_: Exception) {}
            activeRecording = null
            activeFinalizeDeferred = null
            AppResult.Failure(AppError.HardwareUnavailable("Timed out waiting for camera encoder to start"))
        } else {
            result
        }
    }

    override suspend fun stopCapture(): AppResult<CaptureFinalizationResult> = withContext(Dispatchers.Main) {
        val recording = activeRecording ?: return@withContext AppResult.Failure(
            AppError.ConfigurationError("No active recording to stop")
        )

        val deferred = activeFinalizeDeferred
        val targetFile = activeOutputFile ?: File("")

        recording.stop()
        activeRecording = null

        val capResult = kotlinx.coroutines.withTimeoutOrNull(4000L) {
            deferred?.await()
        } ?: run {
            withContext(Dispatchers.IO) {
                val finalLength = targetFile.length()
                val success = targetFile.exists() && finalLength > 0
                CaptureFinalizationResult(
                    file = targetFile,
                    fileSizeBytes = finalLength,
                    durationMs = 0L,
                    isSuccessful = success,
                    failureDetail = if (!success) "Timeout waiting for VideoRecordEvent.Finalize" else null
                )
            }
        }
        activeFinalizeDeferred = null
        AppResult.Success(capResult)
    }

    override fun release() {
        try {
            activeRecording?.stop()
            activeRecording = null
            timestampProcessor?.release()
            timestampProcessor = null
            cameraProvider?.unbindAll()
            previewUseCase?.setSurfaceProvider(null)
            previewUseCase = null
            videoCapture = null
            activeOutputFile = null
        } catch (e: Exception) {
            Log.e(TAG, "Error during pipeline release: ${e.message}", e)
        }
    }

    private suspend fun getCameraProvider(): AppResult<ProcessCameraProvider> = suspendCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                continuation.resume(AppResult.Success(future.get()))
            } catch (e: Exception) {
                continuation.resume(AppResult.Failure(AppError.HardwareUnavailable("Failed to obtain CameraProvider: ${e.message}")))
            }
        }, mainExecutor)
    }
}
