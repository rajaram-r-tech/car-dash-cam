package com.cardashcam.app.recording

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.statemachine.RecordingStateMachine
import com.cardashcam.app.domain.statemachine.TransitionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

/**
 * Production implementation of RecordingEngine coordinating the capture pipeline,
 * staging output files, lifecycle state transitions, segment rotation, and error recovery.
 *
 * All state mutations are serialized using a Mutex. Asynchronous events from older
 * sessions or segments are filtered using session generation tokens to prevent stale state corruption.
 */
class ProductionRecordingEngine(
    private val capturePipeline: CapturePipeline,
    private val outputFileManager: OutputFileManager,
    private val stateMachine: RecordingStateMachine = RecordingStateMachine(),
    private val coroutineScope: CoroutineScope = CoroutineScope(Dispatchers.Default),
    private val rotationTimer: RotationTimer = CoroutineRotationTimer(coroutineScope),
    private val metadataRepository: com.cardashcam.app.domain.contracts.RecordingMetadataRepository? = null,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) : RecordingEngine {

    private val mutex = Mutex()

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    override val state: StateFlow<RecordingState> = _state.asStateFlow()

    private var _activeSession: RecordingSession? = null
    override val activeSession: RecordingSession?
        get() = _activeSession

    private var _activeSegment: VideoSegment? = null
    override val activeSegment: VideoSegment?
        get() = _activeSegment

    private var _lastFinalizedSegment: VideoSegment? = null
    override val lastFinalizedSegment: VideoSegment?
        get() = _lastFinalizedSegment

    private val _finalizedSegments = MutableSharedFlow<VideoSegment>(replay = 1)
    override val finalizedSegments: SharedFlow<VideoSegment> = _finalizedSegments.asSharedFlow()

    private var activeStagingFile: File? = null
    @Volatile
    private var activeSegmentProtected: Boolean = false

    fun protectActiveSegment(): Boolean {
        synchronized(this) {
            val segment = _activeSegment
            return if (segment != null) {
                activeSegmentProtected = true
                _activeSegment = segment.copy(isProtected = true)
                true
            } else {
                false
            }
        }
    }

    override suspend fun startRecording(
        trigger: RecordingTrigger,
        config: RecordingConfiguration
    ): AppResult<RecordingSession> {
        val sessionId = idGenerator()
        val startTimestamp = timeProvider()
        val session = RecordingSession(
            id = sessionId,
            startTimestampUtc = startTimestamp,
            trigger = trigger,
            configuration = config
        )

        var stagingFile: File? = null

        // Step 1: Transition state machine to Preparing under mutex
        mutex.withLock {
            val currentState = _state.value
            if (currentState !is RecordingState.Idle) {
                return AppResult.Failure(
                    AppError.InvalidStateTransition(
                        fromState = currentState::class.simpleName ?: "Unknown",
                        event = "StartCommand"
                    )
                )
            }

            val transition = stateMachine.transition(
                currentState,
                RecordingEvent.StartCommand(sessionId, trigger, config, startTimestamp)
            )

            when (transition) {
                is TransitionResult.Rejected -> {
                    return AppResult.Failure(
                        AppError.InvalidStateTransition(
                            fromState = currentState::class.simpleName ?: "Unknown",
                            event = transition.reason
                        )
                    )
                }
                is TransitionResult.Success -> {
                    _state.value = transition.newState
                    _activeSession = session
                }
            }

            // Create staging output file for initial segment (seq 0)
            val stagingResult = outputFileManager.createStagingFile(sequenceNumber = 0, timestampUtc = startTimestamp)
            if (stagingResult is AppResult.Failure) {
                val error = RecordingError.StorageUnavailable("Failed to create staging file: ${stagingResult.error.message}")
                stateMachine.transition(_state.value, RecordingEvent.InitializationFailed(sessionId, error))
                _state.value = RecordingState.Error(_activeSession, error, isRecoverable = true)
                _activeSession = null
                return AppResult.Failure(stagingResult.error)
            }

            stagingFile = (stagingResult as AppResult.Success).data
            activeStagingFile = stagingFile
        }

        val targetFile = stagingFile ?: return AppResult.Failure(
            AppError.StorageUnavailable("Staging file not initialized")
        )

        // Step 2: Initialize capture pipeline (camera, codecs)
        val initResult = capturePipeline.initialize(config)
        if (initResult is AppResult.Failure) {
            mutex.withLock {
                if (_activeSession?.id == sessionId) {
                    val error = RecordingError.CameraUnavailable(initResult.error.message)
                    stateMachine.transition(_state.value, RecordingEvent.InitializationFailed(sessionId, error))
                    _state.value = RecordingState.Error(_activeSession, error, isRecoverable = true)
                    outputFileManager.cleanupStaging(targetFile)
                    _activeSession = null
                    activeStagingFile = null
                    capturePipeline.release()
                }
            }
            return AppResult.Failure(initResult.error)
        }

        // Step 3: Check if stop was requested while initializing
        mutex.withLock {
            if (_activeSession?.id != sessionId || _state.value !is RecordingState.Preparing) {
                capturePipeline.release()
                outputFileManager.cleanupStaging(targetFile)
                activeStagingFile = null
                return AppResult.Failure(AppError.OperationCancelled("Recording was aborted during preparation"))
            }
        }

        // Step 4: Start hardware capture
        val startCaptureResult = capturePipeline.startCapture(
            outputFile = targetFile,
            sessionId = sessionId,
            onError = ::handleAsynchronousCaptureFailure
        )

        if (startCaptureResult is AppResult.Failure) {
            mutex.withLock {
                if (_activeSession?.id == sessionId) {
                    val error = RecordingError.EncoderInitializationFailed(startCaptureResult.error.message)
                    stateMachine.transition(_state.value, RecordingEvent.InitializationFailed(sessionId, error))
                    _state.value = RecordingState.Error(_activeSession, error, isRecoverable = true)
                    outputFileManager.cleanupStaging(targetFile)
                    _activeSession = null
                    activeStagingFile = null
                    capturePipeline.release()
                }
            }
            return AppResult.Failure(startCaptureResult.error)
        }

        // Step 5: Transition to Recording state
        mutex.withLock {
            if (_activeSession?.id != sessionId || _state.value !is RecordingState.Preparing) {
                // Stop or cancel happened while startCapture was completing
                capturePipeline.release()
                outputFileManager.cleanupStaging(targetFile)
                activeStagingFile = null
                return AppResult.Failure(AppError.OperationCancelled("Recording was aborted during preparation"))
            }

            val initialSegment = VideoSegment(
                id = idGenerator(),
                sessionId = sessionId,
                sequenceNumber = 0,
                startTimestampUtc = timeProvider(),
                mediaLocation = targetFile.absolutePath,
                status = SegmentStatus.IN_PROGRESS
            )

            val transition = stateMachine.transition(
                _state.value,
                RecordingEvent.PipelineReady(sessionId, initialSegment)
            )

            when (transition) {
                is TransitionResult.Rejected -> {
                    capturePipeline.release()
                    outputFileManager.cleanupStaging(targetFile)
                    _activeSession = null
                    activeStagingFile = null
                    return AppResult.Failure(
                        AppError.InvalidStateTransition(
                            fromState = _state.value::class.simpleName ?: "Unknown",
                            event = transition.reason
                        )
                    )
                }
                is TransitionResult.Success -> {
                    _state.value = transition.newState
                    _activeSegment = initialSegment
                    metadataRepository?.saveSession(session)
                    metadataRepository?.saveSegment(initialSegment)
                    scheduleNextRotation(config.segmentDurationSeconds)
                    return AppResult.Success(session)
                }
            }
        }
    }

    override suspend fun rotateSegment(): AppResult<VideoSegment> {
        val currentSession: RecordingSession
        val currentSegment: VideoSegment
        val outgoingStaging: File
        val nextStaging: File
        val nextSeq: Int
        val sessionId: String

        // Step 1: Transition to RotatingSegment under mutex
        mutex.withLock {
            val currentState = _state.value
            if (currentState !is RecordingState.Recording) {
                return AppResult.Failure(
                    AppError.InvalidStateTransition(
                        fromState = currentState::class.simpleName ?: "Unknown",
                        event = "RotateSegmentCommand"
                    )
                )
            }

            currentSession = _activeSession ?: return AppResult.Failure(AppError.ConfigurationError("No active session"))
            currentSegment = _activeSegment ?: return AppResult.Failure(AppError.ConfigurationError("No active segment"))
            outgoingStaging = activeStagingFile ?: return AppResult.Failure(AppError.StorageUnavailable("No active staging file"))
            sessionId = currentSession.id
            nextSeq = currentSegment.sequenceNumber + 1

            val transition = stateMachine.transition(
                currentState,
                RecordingEvent.RotateSegmentCommand(sessionId)
            )
            when (transition) {
                is TransitionResult.Rejected -> {
                    return AppResult.Failure(
                        AppError.InvalidStateTransition(fromState = "Recording", event = transition.reason)
                    )
                }
                is TransitionResult.Success -> {
                    _state.value = transition.newState
                }
            }

            // Pre-create next staging file
            val nextStagingResult = outputFileManager.createStagingFile(sequenceNumber = nextSeq, timestampUtc = timeProvider())
            if (nextStagingResult is AppResult.Failure) {
                val error = RecordingError.StorageUnavailable(
                    "Failed to create staging file for segment $nextSeq: ${nextStagingResult.error.message}"
                )
                stateMachine.transition(_state.value, RecordingEvent.FailureOccurred(sessionId, error))
                _state.value = RecordingState.Error(currentSession, error, isRecoverable = true)
                rotationTimer.cancel()
                capturePipeline.stopCapture()
                outputFileManager.finalizeFile(outgoingStaging, isSuccessful = false)
                capturePipeline.release()
                _activeSession = null
                _activeSegment = null
                activeStagingFile = null
                return AppResult.Failure(nextStagingResult.error)
            }
            nextStaging = (nextStagingResult as AppResult.Success).data
        }

        // Step 2: Hardware stop and muxer flush for outgoing segment
        val stopCaptureResult = capturePipeline.stopCapture()
        val stopTimestamp = timeProvider()

        // Step 3: File validation and atomic promotion from .tmp.mp4 to .mp4
        val isClean = stopCaptureResult is AppResult.Success && stopCaptureResult.data.isSuccessful
        val fileFinalizeResult = outputFileManager.finalizeFile(outgoingStaging, isClean)

        if (stopCaptureResult is AppResult.Failure || fileFinalizeResult is AppResult.Failure) {
            val detail = (stopCaptureResult as? AppResult.Failure)?.error?.message
                ?: (fileFinalizeResult as? AppResult.Failure)?.error?.message
                ?: "Unknown finalization failure"
            val error = RecordingError.SegmentFinalizationFailed(currentSegment.id, detail)

            mutex.withLock {
                stateMachine.transition(_state.value, RecordingEvent.FailureOccurred(sessionId, error))
                _state.value = RecordingState.Error(currentSession, error, isRecoverable = true)
                rotationTimer.cancel()
                outputFileManager.cleanupStaging(nextStaging)
                capturePipeline.release()
                _activeSession = null
                _activeSegment = null
                activeStagingFile = null
            }
            return AppResult.Failure(AppError.StorageUnavailable("Failed to finalize outgoing segment: $detail"))
        }

        val finalizedFile = (fileFinalizeResult as AppResult.Success).data
        val capInfo = (stopCaptureResult as AppResult.Success).data
        val completedSegment = currentSegment.markCompleted(
            endTimestamp = stopTimestamp,
            mediaLocation = finalizedFile.absolutePath,
            fileSizeBytes = if (capInfo.fileSizeBytes > 0) capInfo.fileSizeBytes else finalizedFile.length(),
            durationMs = if (capInfo.durationMs > 0) capInfo.durationMs else (stopTimestamp - currentSegment.startTimestampUtc)
        ).copy(isProtected = currentSegment.isProtected || activeSegmentProtected)
        activeSegmentProtected = false

        // Step 4: Check if stopRecording() was called while rotation was finalizing
        mutex.withLock {
            if (_state.value !is RecordingState.RotatingSegment || _activeSession?.id != sessionId) {
                _lastFinalizedSegment = completedSegment
                _finalizedSegments.emit(completedSegment)
                outputFileManager.cleanupStaging(nextStaging)
                if (_state.value is RecordingState.Stopping) {
                    stateMachine.transition(_state.value, RecordingEvent.FinalizationCompleted(sessionId))
                    _state.value = RecordingState.Idle
                    _activeSession = null
                    _activeSegment = null
                    activeStagingFile = null
                    capturePipeline.release()
                }
                return AppResult.Success(completedSegment)
            }
        }

        // Step 5: Start capture on next segment
        val startNextResult = capturePipeline.startCapture(
            outputFile = nextStaging,
            sessionId = sessionId,
            onError = ::handleAsynchronousCaptureFailure
        )

        if (startNextResult is AppResult.Failure) {
            val error = RecordingError.EncoderInitializationFailed(
                "Failed to start segment $nextSeq: ${startNextResult.error.message}"
            )
            mutex.withLock {
                stateMachine.transition(_state.value, RecordingEvent.FailureOccurred(sessionId, error))
                _state.value = RecordingState.Error(currentSession, error, isRecoverable = true)
                rotationTimer.cancel()
                outputFileManager.cleanupStaging(nextStaging)
                capturePipeline.release()
                _lastFinalizedSegment = completedSegment
                _finalizedSegments.emit(completedSegment)
                _activeSession = null
                _activeSegment = null
                activeStagingFile = null
            }
            return AppResult.Failure(startNextResult.error)
        }

        // Step 6: Complete transition back to Recording state
        mutex.withLock {
            if (_state.value !is RecordingState.RotatingSegment || _activeSession?.id != sessionId) {
                // Stop or cancel happened while startCapture was finishing
                capturePipeline.stopCapture()
                outputFileManager.cleanupStaging(nextStaging)
                _lastFinalizedSegment = completedSegment
                _finalizedSegments.emit(completedSegment)
                return AppResult.Success(completedSegment)
            }

            val nextSegment = VideoSegment(
                id = idGenerator(),
                sessionId = sessionId,
                sequenceNumber = nextSeq,
                startTimestampUtc = timeProvider(),
                mediaLocation = nextStaging.absolutePath,
                status = SegmentStatus.IN_PROGRESS
            )

            val transition = stateMachine.transition(
                _state.value,
                RecordingEvent.SegmentRotated(sessionId, nextSegment, completedSegment)
            )

            when (transition) {
                is TransitionResult.Rejected -> {
                    val error = RecordingError.InvalidStateTransition("RotatingSegment", transition.reason)
                    _state.value = RecordingState.Error(currentSession, error, isRecoverable = true)
                    rotationTimer.cancel()
                    capturePipeline.release()
                    outputFileManager.cleanupStaging(nextStaging)
                    _activeSession = null
                    _activeSegment = null
                    activeStagingFile = null
                    return AppResult.Failure(
                        AppError.InvalidStateTransition(fromState = "RotatingSegment", event = transition.reason)
                    )
                }
                is TransitionResult.Success -> {
                    _state.value = transition.newState
                    _activeSegment = nextSegment
                    activeStagingFile = nextStaging
                    _lastFinalizedSegment = completedSegment
                    metadataRepository?.saveSegment(completedSegment)
                    metadataRepository?.saveSegment(nextSegment)
                    _finalizedSegments.emit(completedSegment)
                    scheduleNextRotation(currentSession.configuration.segmentDurationSeconds)
                    return AppResult.Success(completedSegment)
                }
            }
        }
    }

    override suspend fun stopRecording(reason: StopReason): AppResult<VideoSegment?> = mutex.withLock {
        rotationTimer.cancel()
        val currentState = _state.value
        val currentSession = _activeSession
        val currentSegment = _activeSegment
        val staging = activeStagingFile

        when (currentState) {
            is RecordingState.Idle -> {
                return AppResult.Failure(
                    AppError.InvalidStateTransition(
                        fromState = "Idle",
                        event = "Cannot stop recording: engine is in Idle state"
                    )
                )
            }
            is RecordingState.Stopping -> {
                return AppResult.Failure(
                    AppError.InvalidStateTransition(
                        fromState = "Stopping",
                        event = "Cannot stop recording: stop is already in progress"
                    )
                )
            }
            is RecordingState.Error -> {
                return AppResult.Failure(
                    AppError.InvalidStateTransition(
                        fromState = "Error",
                        event = "Cannot stop recording: engine is in Error state"
                    )
                )
            }
            is RecordingState.Preparing -> {
                val sessionId = currentSession?.id ?: ""
                val stopTimestamp = timeProvider()
                stateMachine.transition(currentState, RecordingEvent.StopCommand(reason, stopTimestamp))
                _state.value = RecordingState.Stopping(
                    currentSession ?: RecordingSession(
                        id = sessionId,
                        startTimestampUtc = 0L,
                        trigger = RecordingTrigger.MANUAL,
                        configuration = RecordingConfiguration()
                    ),
                    null,
                    reason
                )

                capturePipeline.release()
                outputFileManager.cleanupStaging(staging)
                activeStagingFile = null
                _activeSession = null
                _activeSegment = null

                stateMachine.transition(_state.value, RecordingEvent.FinalizationCompleted(sessionId))
                _state.value = RecordingState.Idle
                return AppResult.Success(null)
            }
            is RecordingState.RotatingSegment -> {
                val sessionId = currentSession?.id ?: ""
                val stopTimestamp = timeProvider()
                stateMachine.transition(currentState, RecordingEvent.StopCommand(reason, stopTimestamp))
                _state.value = RecordingState.Stopping(
                    currentSession ?: RecordingSession(
                        id = sessionId,
                        startTimestampUtc = 0L,
                        trigger = RecordingTrigger.MANUAL,
                        configuration = RecordingConfiguration()
                    ),
                    currentSegment?.markFinalizing(),
                    reason
                )

                // The in-flight rotateSegment() call will finish finalizing the outgoing segment,
                // detect that the state is Stopping, transition to Idle, and release resources.
                return AppResult.Success(_lastFinalizedSegment)
            }
            is RecordingState.Recording -> {
                if (currentSession == null || currentSegment == null) {
                    return AppResult.Failure(AppError.ConfigurationError("Missing active session or segment state"))
                }

                val sessionId = currentSession.id
                val stopTimestamp = timeProvider()

                // 1. Move to Stopping
                val transition = stateMachine.transition(
                    currentState,
                    RecordingEvent.StopCommand(reason, stopTimestamp)
                )

                val finalizingSegment = currentSegment.markFinalizing()
                _state.value = RecordingState.Stopping(currentSession, finalizingSegment, reason)

                // 2. Hardware stop and muxer flush
                val stopCaptureResult = capturePipeline.stopCapture()
                if (stopCaptureResult is AppResult.Failure) {
                    val error = RecordingError.EncoderInitializationFailed("Stop capture failed: ${stopCaptureResult.error.message}")
                    stateMachine.transition(_state.value, RecordingEvent.FailureOccurred(sessionId, error))
                    _state.value = RecordingState.Error(currentSession, error, isRecoverable = true)
                    val corruptedFileRes = staging?.let { outputFileManager.finalizeFile(it, isSuccessful = false) }
                    val corruptedLocation = (corruptedFileRes as? AppResult.Success)?.data?.absolutePath ?: staging?.absolutePath
                    val corruptedSegment = finalizingSegment.copy(
                        status = SegmentStatus.CORRUPTED,
                        mediaLocation = corruptedLocation
                    )
                    metadataRepository?.saveSegment(corruptedSegment)
                    _activeSession = null
                    _activeSegment = null
                    activeStagingFile = null
                    capturePipeline.release()
                    return AppResult.Failure(stopCaptureResult.error)
                }

                val finalizationInfo = (stopCaptureResult as AppResult.Success).data

                // 3. File validation and atomic rename from .tmp.mp4 to .mp4
                val fileFinalizeResult = if (staging != null) {
                    outputFileManager.finalizeFile(staging, finalizationInfo.isSuccessful)
                } else {
                    AppResult.Failure(AppError.StorageUnavailable("Staging file reference lost"))
                }

                if (fileFinalizeResult is AppResult.Failure) {
                    val error = RecordingError.StorageUnavailable("Output finalization failed: ${fileFinalizeResult.error.message}")
                    stateMachine.transition(_state.value, RecordingEvent.FailureOccurred(sessionId, error))
                    _state.value = RecordingState.Error(currentSession, error, isRecoverable = true)
                    val corruptedSegment = finalizingSegment.copy(
                        status = SegmentStatus.CORRUPTED,
                        mediaLocation = staging?.absolutePath
                    )
                    metadataRepository?.saveSegment(corruptedSegment)
                    _activeSession = null
                    _activeSegment = null
                    activeStagingFile = null
                    capturePipeline.release()
                    return AppResult.Failure(fileFinalizeResult.error)
                }

                val finalizedFile = (fileFinalizeResult as AppResult.Success).data
                val completedSegment = finalizingSegment.markCompleted(
                    endTimestamp = stopTimestamp,
                    mediaLocation = finalizedFile.absolutePath,
                    fileSizeBytes = if (finalizationInfo.fileSizeBytes > 0) finalizationInfo.fileSizeBytes else finalizedFile.length(),
                    durationMs = if (finalizationInfo.durationMs > 0) finalizationInfo.durationMs else (stopTimestamp - currentSegment.startTimestampUtc)
                ).copy(isProtected = finalizingSegment.isProtected || activeSegmentProtected)
                activeSegmentProtected = false

                _lastFinalizedSegment = completedSegment
                metadataRepository?.saveSegment(completedSegment)
                metadataRepository?.saveSession(currentSession.finalized(stopTimestamp))
                _finalizedSegments.emit(completedSegment)
                _activeSession = null
                _activeSegment = null
                activeStagingFile = null

                // 4. Transition to Idle
                stateMachine.transition(_state.value, RecordingEvent.FinalizationCompleted(sessionId))
                _state.value = RecordingState.Idle
                capturePipeline.release()

                return AppResult.Success(completedSegment)
            }
            is RecordingState.RecoveryRequired -> {
                return AppResult.Failure(
                    AppError.InvalidStateTransition(
                        fromState = "RecoveryRequired",
                        event = "Cannot stop recording: recovery required"
                    )
                )
            }
        }
    }

    override suspend fun acknowledgeError(): AppResult<Unit> = mutex.withLock {
        val currentState = _state.value
        if (currentState !is RecordingState.Error) {
            return AppResult.Failure(
                AppError.InvalidStateTransition(
                    fromState = currentState::class.simpleName ?: "Unknown",
                    event = "Cannot acknowledge error: not in Error state"
                )
            )
        }

        val transition = stateMachine.transition(currentState, RecordingEvent.AcknowledgeError)
        return when (transition) {
            is TransitionResult.Rejected -> {
                AppResult.Failure(
                    AppError.InvalidStateTransition(
                        fromState = currentState::class.simpleName ?: "Unknown",
                        event = transition.reason
                    )
                )
            }
            is TransitionResult.Success -> {
                _state.value = transition.newState
                _activeSession = null
                _activeSegment = null
                activeStagingFile = null
                AppResult.Success(Unit)
            }
        }
    }

    override fun release() {
        try {
            rotationTimer.cancel()
            capturePipeline.release()
            activeStagingFile?.let { outputFileManager.cleanupStaging(it) }
            activeStagingFile = null
            _activeSession = null
            _activeSegment = null
            _state.value = RecordingState.Idle
        } catch (_: Exception) {
            // Safe release
        }
    }

    private fun scheduleNextRotation(durationSeconds: Int) {
        rotationTimer.cancel()
        rotationTimer.scheduleRotation(durationSeconds * 1000L) {
            rotateSegment()
        }
    }

    internal fun handleAsynchronousCaptureFailure(sessionId: String, error: AppError) {
        coroutineScope.launch {
            mutex.withLock {
                // Reject stale callbacks from older or canceled sessions
                if (_activeSession?.id != sessionId) {
                    return@launch
                }

                val currentState = _state.value
                if (currentState is RecordingState.Recording || currentState is RecordingState.RotatingSegment) {
                    rotationTimer.cancel()
                    val recordingError = when (error) {
                        is AppError.StorageUnavailable -> RecordingError.StorageUnavailable(error.message)
                        else -> RecordingError.EncoderInitializationFailed(error.message)
                    }

                    stateMachine.transition(currentState, RecordingEvent.FailureOccurred(sessionId, recordingError))
                    _state.value = RecordingState.Error(_activeSession, recordingError, isRecoverable = true)

                    capturePipeline.release()
                    activeStagingFile?.let { outputFileManager.finalizeFile(it, isSuccessful = false) }
                    activeStagingFile = null
                    _activeSession = null
                    _activeSegment = null
                }
            }
        }
    }

    fun attachPreview(pv: androidx.camera.view.PreviewView) {
        (capturePipeline as? CameraXCapturePipeline)?.attachPreview(pv)
    }

    fun detachPreview() {
        (capturePipeline as? CameraXCapturePipeline)?.detachPreview()
    }
}
