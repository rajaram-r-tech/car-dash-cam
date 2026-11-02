package com.cardashcam.app.poc

import android.content.Context
import android.util.Log
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor

data class SegmentMetrics(
    val file: File,
    val fileSizeBytes: Long,
    val durationMs: Long,
    val isPlayable: Boolean
)

data class PocState(
    val isCameraBound: Boolean = false,
    val isRecording: Boolean = false,
    val currentSegmentIndex: Int = 0,
    val activeSegmentFile: File? = null,
    val completedSegments: List<SegmentMetrics> = emptyList(),
    val isTimestampBurnedIn: Boolean = true,
    val negotiatedResolution: String = "1080p (Target)",
    val lastError: String? = null
)

/**
 * P04 Engineering Proof of Concept: CameraX VideoCapture + Hardware Encoder + Timestamp Overlay.
 */
class CameraEncoderPoc(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner
) {
    companion object {
        private const val TAG = "CameraEncoderPoc"
    }

    private val mainExecutor: Executor = ContextCompat.getMainExecutor(context)
    private var cameraProvider: ProcessCameraProvider? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var timestampProcessor: TimestampSurfaceProcessor? = null
    private var currentSegmentIndex = 0

    var stateListener: ((PocState) -> Unit)? = null
    private var currentState = PocState()
        set(value) {
            field = value
            mainExecutor.execute { stateListener?.invoke(value) }
        }

    fun initializeCamera(
        previewView: PreviewView,
        onInitialized: (Boolean, String?) -> Unit
    ) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            try {
                cameraProvider = cameraProviderFuture.get()
                bindCameraUseCases(previewView)
                onInitialized(true, null)
            } catch (e: Exception) {
                Log.e(TAG, "Camera initialization failed: ${e.message}", e)
                currentState = currentState.copy(lastError = e.message)
                onInitialized(false, e.message)
            }
        }, mainExecutor)
    }

    private fun bindCameraUseCases(previewView: PreviewView) {
        val provider = cameraProvider ?: return

        // 1. Unbind previous use cases
        provider.unbindAll()

        // 2. Select default rear-facing camera
        val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

        // 3. Build Preview
        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }

        // 4. Build QualitySelector targeting 1080p at 30fps with 720p fallback
        val qualitySelector = QualitySelector.fromOrderedList(
            listOf(Quality.FHD, Quality.HD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
        )

        val recorder = Recorder.Builder()
            .setQualitySelector(qualitySelector)
            .setExecutor(mainExecutor)
            .build()

        videoCapture = VideoCapture.withOutput(recorder)

        // 5. Build CameraEffect for burned-in timestamp
        val effect = try {
            timestampProcessor = TimestampSurfaceProcessor()
            timestampProcessor?.createCameraEffect()
        } catch (e: Exception) {
            Log.w(TAG, "Timestamp overlay processor unavailable, continuing without effect: ${e.message}")
            null
        }

        val useCaseGroupBuilder = UseCaseGroup.Builder()
            .addUseCase(preview)
            .addUseCase(videoCapture!!)

        if (effect != null) {
            useCaseGroupBuilder.addEffect(effect)
            currentState = currentState.copy(isTimestampBurnedIn = true)
        } else {
            currentState = currentState.copy(isTimestampBurnedIn = false)
        }

        // 6. Bind to lifecycle
        try {
            provider.bindToLifecycle(
                lifecycleOwner,
                cameraSelector,
                useCaseGroupBuilder.build()
            )
            currentState = currentState.copy(
                isCameraBound = true,
                negotiatedResolution = "1080p (FHD requested)"
            )
            Log.i(TAG, "Camera use cases bound successfully.")
        } catch (e: Exception) {
            Log.e(TAG, "Binding use cases failed: ${e.message}", e)
            currentState = currentState.copy(lastError = "Binding error: ${e.message}")
        }
    }

    fun startRecording(
        outputDirectory: File,
        onSegmentComplete: (SegmentMetrics) -> Unit
    ) {
        val vc = videoCapture ?: run {
            currentState = currentState.copy(lastError = "VideoCapture not initialized")
            return
        }

        if (currentState.isRecording) {
            Log.w(TAG, "Recording already active.")
            return
        }

        currentSegmentIndex = 1
        startSegment(outputDirectory, currentSegmentIndex, onSegmentComplete)
    }

    private fun startSegment(
        outputDirectory: File,
        segmentIndex: Int,
        onSegmentComplete: (SegmentMetrics) -> Unit
    ) {
        val vc = videoCapture ?: return

        if (!outputDirectory.exists()) {
            outputDirectory.mkdirs()
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val segmentFile = File(outputDirectory, "POC_DASHCAM_${timestamp}_seg${segmentIndex}.mp4")
        val fileOutputOptions = FileOutputOptions.Builder(segmentFile).build()

        var segmentStartTime = System.currentTimeMillis()

        activeRecording = vc.output
            .prepareRecording(context, fileOutputOptions)
            .start(mainExecutor) { recordEvent ->
                when (recordEvent) {
                    is VideoRecordEvent.Start -> {
                        segmentStartTime = System.currentTimeMillis()
                        currentState = currentState.copy(
                            isRecording = true,
                            currentSegmentIndex = segmentIndex,
                            activeSegmentFile = segmentFile
                        )
                        Log.i(TAG, "Segment $segmentIndex started: ${segmentFile.absolutePath}")
                    }
                    is VideoRecordEvent.Finalize -> {
                        val durationMs = System.currentTimeMillis() - segmentStartTime
                        val fileLength = segmentFile.length()
                        val isPlayable = !recordEvent.hasError() && fileLength > 0

                        val metrics = SegmentMetrics(
                            file = segmentFile,
                            fileSizeBytes = fileLength,
                            durationMs = durationMs,
                            isPlayable = isPlayable
                        )

                        val updatedList = currentState.completedSegments + metrics
                        currentState = currentState.copy(
                            isRecording = false,
                            completedSegments = updatedList,
                            activeSegmentFile = null
                        )

                        if (recordEvent.hasError()) {
                            Log.e(TAG, "Segment $segmentIndex error: ${recordEvent.error}")
                            currentState = currentState.copy(lastError = "Finalize error code: ${recordEvent.error}")
                        } else {
                            Log.i(TAG, "Segment $segmentIndex finalized cleanly. Size: $fileLength bytes, Duration: ${durationMs}ms")
                        }
                        onSegmentComplete(metrics)
                    }
                }
            }
    }

    fun rotateNextSegment(
        outputDirectory: File,
        onSegmentComplete: (SegmentMetrics) -> Unit
    ) {
        if (!currentState.isRecording) {
            Log.w(TAG, "Cannot rotate when not recording.")
            return
        }

        // Stop current segment; upon finalize, start next segment immediately
        activeRecording?.stop()
        activeRecording = null
        currentSegmentIndex++

        mainExecutor.execute {
            startSegment(outputDirectory, currentSegmentIndex, onSegmentComplete)
        }
    }

    fun stopRecording() {
        if (!currentState.isRecording) return
        activeRecording?.stop()
        activeRecording = null
    }

    fun release() {
        stopRecording()
        timestampProcessor?.release()
        timestampProcessor = null
        cameraProvider?.unbindAll()
        cameraProvider = null
        currentState = PocState()
        Log.i(TAG, "CameraEncoderPoc fully released.")
    }
}
