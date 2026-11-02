package com.cardashcam.app.ui.recording

import com.cardashcam.app.domain.models.RecordingConfiguration
import com.cardashcam.app.domain.models.RecordingError
import com.cardashcam.app.domain.models.RecordingSession
import com.cardashcam.app.domain.models.RecordingState
import com.cardashcam.app.domain.power.AutoRecordingState
import com.cardashcam.app.storage.StorageMonitor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/**
 * State holder and action coordinator for the MainRecordingScreen.
 * Independent of Compose UI lifecycle, ensuring screen recreation or recomposition
 * never interrupts or drops an ongoing recording session.
 */
class MainRecordingStateHolder(
    private val serviceState: StateFlow<RecordingState>,
    private val autoRecordingState: StateFlow<AutoRecordingState> = MutableStateFlow(AutoRecordingState()),
    private val storageMonitor: StorageMonitor,
    private val coroutineScope: CoroutineScope,
    private val onStartAction: (RecordingConfiguration) -> Unit,
    private val onStopAction: () -> Unit,
    private val onAcknowledgeErrorAction: () -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    private val _uiState = MutableStateFlow(
        MainRecordingUiState(
            recordingState = serviceState.value,
            storageStatus = storageMonitor.queryStorageStatus(),
            autoRecordingState = autoRecordingState.value
        )
    )
    val uiState: StateFlow<MainRecordingUiState> = _uiState.asStateFlow()

    private var durationTickerJob: Job? = null

    init {
        // 1. Observe service recording state
        coroutineScope.launch {
            serviceState.collectLatest { recState ->
                handleRecordingStateChanged(recState)
            }
        }

        // 2. Observe auto-recording power state
        coroutineScope.launch {
            autoRecordingState.collectLatest { autoState ->
                _uiState.update { it.copy(autoRecordingState = autoState) }
            }
        }

        // 3. Periodic storage status refresh
        coroutineScope.launch {
            while (isActive) {
                refreshStorage()
                delay(10_000) // check every 10 seconds
            }
        }
    }

    fun setCameraPermission(granted: Boolean) {
        _uiState.update { it.copy(hasCameraPermission = granted) }
    }

    fun refreshStorage() {
        val status = storageMonitor.queryStorageStatus()
        _uiState.update { it.copy(storageStatus = status) }
    }

    private fun handleRecordingStateChanged(recState: RecordingState) {
        val session: RecordingSession? = when (recState) {
            is RecordingState.Preparing -> recState.session
            is RecordingState.Recording -> recState.session
            is RecordingState.RotatingSegment -> recState.session
            is RecordingState.Stopping -> recState.session
            is RecordingState.Error -> recState.previousSession
            else -> null
        }

        val segment = (recState as? RecordingState.Recording)?.activeSegment
            ?: (recState as? RecordingState.RotatingSegment)?.finalizingSegment

        _uiState.update { current ->
            val feedbackMsg = when (recState) {
                is RecordingState.Preparing -> "Preparing camera and encoder..."
                is RecordingState.Recording -> "Recording active (Session: ${session?.id?.take(8) ?: ""})"
                is RecordingState.RotatingSegment -> "Rotating video segment..."
                is RecordingState.Stopping -> "Finalizing video segment..."
                is RecordingState.Error -> {
                    when (val err = recState.error) {
                        is RecordingError.PermissionMissing -> "Camera permission is required to record video. Please grant access in settings."
                        is RecordingError.CameraUnavailable -> "Camera is unavailable: ${err.reason}; close other camera apps and retry."
                        is RecordingError.EncoderInitializationFailed -> "Hardware video encoder error. Tap Retry to restart recording."
                        is RecordingError.StorageExhausted -> "Recording stopped because storage is full. Free up space in the library."
                        is RecordingError.StorageUnavailable -> "Storage media is unavailable or inaccessible: ${err.detail}"
                        is RecordingError.SegmentFinalizationFailed -> "Recording could not be finalized; the file may be incomplete."
                        is RecordingError.RecordingInterrupted -> "Recording was interrupted: ${err.cause}"
                        is RecordingError.ThermalCritical -> "Device temperature critically high. Recording halted for hardware safety."
                        else -> "Recording failed: ${err.message}"
                    }
                }
                is RecordingState.RecoveryRequired -> "Storage recovery required before recording"
                is RecordingState.Idle -> if (current.recordingState == RecordingState.Idle) current.userFeedbackMessage else null
            }
            current.copy(
                recordingState = recState,
                activeSession = session,
                activeSegment = segment,
                userFeedbackMessage = feedbackMsg,
                isActionInProgress = false
            )
        }

        // Monotonic duration ticker management
        if (session != null && (recState is RecordingState.Recording || recState is RecordingState.RotatingSegment)) {
            startDurationTicker(session.startTimestampUtc)
        } else if (recState is RecordingState.Idle) {
            stopDurationTicker()
            _uiState.update { it.copy(elapsedDurationMs = 0L) }
        }
    }

    private fun startDurationTicker(startTimestampUtc: Long) {
        if (durationTickerJob?.isActive == true) return

        durationTickerJob = coroutineScope.launch {
            while (isActive) {
                val elapsed = (clock() - startTimestampUtc).coerceAtLeast(0L)
                _uiState.update { it.copy(elapsedDurationMs = elapsed) }
                delay(500) // refresh display twice a second
            }
        }
    }

    private fun stopDurationTicker() {
        durationTickerJob?.cancel()
        durationTickerJob = null
    }

    fun onStartRecordingClicked(config: RecordingConfiguration = RecordingConfiguration()) {
        val current = _uiState.value

        // Prevent starting if permission is not granted
        if (!current.hasCameraPermission) {
            _uiState.update { it.copy(userFeedbackMessage = "Camera permission is required to record.") }
            return
        }

        // Prevent starting if storage is critical
        if (current.storageStatus.isStorageCritical) {
            _uiState.update { it.copy(userFeedbackMessage = "Cannot start: Storage critically low.") }
            return
        }

        // Idempotency: Prevent duplicate start if not Idle
        if (!current.isIdle) {
            return
        }

        _uiState.update { it.copy(isActionInProgress = true, userFeedbackMessage = "Starting recording...") }
        onStartAction(config)

        // Safety fallback to prevent UI lockup if start command is dropped or rejected
        coroutineScope.launch {
            delay(8000)
            if (_uiState.value.isActionInProgress) {
                _uiState.update { it.copy(isActionInProgress = false) }
            }
        }
    }

    fun onStopRecordingClicked() {
        val current = _uiState.value

        // Idempotency: Only stop if active or preparing
        if (current.isIdle || current.isStopping) {
            return
        }

        _uiState.update { it.copy(isActionInProgress = true, userFeedbackMessage = "Stopping recording...") }
        onStopAction()

        // Safety fallback to prevent UI lockup if stop command is dropped or rejected
        coroutineScope.launch {
            delay(8000)
            if (_uiState.value.isActionInProgress) {
                _uiState.update { it.copy(isActionInProgress = false) }
            }
        }
    }

    fun onAcknowledgeErrorClicked() {
        onAcknowledgeErrorAction()
        _uiState.update { it.copy(userFeedbackMessage = null) }
    }

    fun onRetryRecordingClicked(config: RecordingConfiguration = RecordingConfiguration()) {
        val current = _uiState.value
        if (!current.isError || current.isActionInProgress) return

        onAcknowledgeErrorAction()
        _uiState.update { it.copy(userFeedbackMessage = "Retrying recording...", isActionInProgress = true) }
        onStartAction(config)

        coroutineScope.launch {
            delay(8000)
            if (_uiState.value.isActionInProgress) {
                _uiState.update { it.copy(isActionInProgress = false) }
            }
        }
    }
}
