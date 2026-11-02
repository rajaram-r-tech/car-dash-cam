package com.cardashcam.app.domain.power

import com.cardashcam.app.domain.contracts.RecordingController
import com.cardashcam.app.domain.models.RecordingConfiguration
import com.cardashcam.app.domain.models.RecordingState
import com.cardashcam.app.domain.models.RecordingTrigger
import com.cardashcam.app.domain.models.StopReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates automatic dashcam recording based on the device's charging state,
 * user preferences, disconnect grace periods, and Android platform execution restrictions.
 */
class AutoRecordingCoordinator(
    private val chargingDetector: ChargingStateDetector,
    private val recordingController: RecordingController,
    private val preferences: AutoRecordingPreferences,
    private val permissionChecker: CameraStartPermissionChecker,
    private val scheduler: GracePeriodScheduler,
    private val coroutineScope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    private val mutex = Mutex()

    private val _state = MutableStateFlow(
        AutoRecordingState(
            isPowerConnected = false,
            isGracePeriodActive = false,
            gracePeriodRemainingSeconds = 0,
            isManualOverrideActive = preferences.isManualStopOverrideActive,
            lastBlockedReason = null
        )
    )
    val state: StateFlow<AutoRecordingState> = _state.asStateFlow()

    private var activeGraceTask: CancellableTask? = null
    private var isStarted = false
    private var chargingObserverJob: Job? = null
    private var engineObserverJob: Job? = null

    /**
     * Initializes monitoring of charging events and engine state.
     * Reconciles current power state immediately to handle process recreation.
     */
    fun start() {
        if (isStarted) return
        isStarted = true

        chargingDetector.startMonitoring()

        // 1. Observe charging status changes (StateFlow immediately emits initial queryCurrentStatus())
        chargingObserverJob = coroutineScope.launch {
            chargingDetector.chargingStatus.collect { status ->
                handleChargingStatusChanged(status)
            }
        }

        // 2. Observe recording engine state changes
        engineObserverJob = coroutineScope.launch {
            recordingController.state.collect { engineState ->
                handleEngineStateChanged(engineState)
            }
        }
    }

    /**
     * Stops monitoring and releases any active grace period tasks.
     */
    fun stop() {
        if (!isStarted) return
        isStarted = false

        chargingDetector.stopMonitoring()
        chargingObserverJob?.cancel()
        chargingObserverJob = null
        engineObserverJob?.cancel()
        engineObserverJob = null

        cancelGracePeriodInternal()
    }

    private suspend fun handleChargingStatusChanged(status: ChargingStatus) = mutex.withLock {
        val wasConnected = _state.value.isPowerConnected
        val isConnected = status.isConnected

        _state.update {
            it.copy(
                isPowerConnected = isConnected,
                powerSource = status.powerSource
            )
        }

        if (isConnected && !wasConnected) {
            // New power session detected!
            // Invariant: Physical power disconnection followed by reconnection clears manual override
            preferences.isManualStopOverrideActive = false
            _state.update { it.copy(isManualOverrideActive = false) }

            // Cancel any pending grace period
            cancelGracePeriodInternal()

            evaluateAutoStart()
        } else if (isConnected && wasConnected) {
            // Power remains connected or reconnected during grace period
            if (_state.value.isGracePeriodActive) {
                cancelGracePeriodInternal()
            }

            val engineState = recordingController.state.value
            if (engineState is RecordingState.Idle && !preferences.isManualStopOverrideActive) {
                evaluateAutoStart()
            }
        } else if (!isConnected && wasConnected) {
            // Power disconnected: begin grace period if recording
            handlePowerDisconnected()
        }
    }

    private fun handlePowerDisconnected() {
        val currentState = recordingController.state.value
        val isRecording = currentState is RecordingState.Recording ||
                currentState is RecordingState.Preparing ||
                currentState is RecordingState.RotatingSegment

        if (!isRecording) {
            cancelGracePeriodInternal()
            return
        }

        val graceSeconds = preferences.disconnectGracePeriodSeconds
        if (graceSeconds <= 0) {
            coroutineScope.launch {
                recordingController.stopRecording(StopReason.POWER_DISCONNECTED)
            }
            return
        }

        cancelGracePeriodInternal()
        val targetSessionId = recordingController.activeSession?.id

        _state.update {
            it.copy(
                isGracePeriodActive = true,
                gracePeriodRemainingSeconds = graceSeconds
            )
        }

        activeGraceTask = scheduler.schedule(graceSeconds * 1000L) {
            onGracePeriodExpired(targetSessionId)
        }
    }

    private suspend fun onGracePeriodExpired(expectedSessionId: String?) = mutex.withLock {
        // Invariant 1: If power reconnected while grace timer was waiting, do not stop
        if (chargingDetector.chargingStatus.value.isConnected) {
            _state.update { it.copy(isGracePeriodActive = false, gracePeriodRemainingSeconds = 0) }
            return@withLock
        }

        // Invariant 2: Stale timer check. Ensure the active session is still the session being timed
        val currentSessionId = recordingController.activeSession?.id
        if (expectedSessionId != null && currentSessionId != expectedSessionId) {
            // A newer session was started or session ended independently
            _state.update { it.copy(isGracePeriodActive = false, gracePeriodRemainingSeconds = 0) }
            return@withLock
        }

        // Grace period expired with power still disconnected: execute controlled stop
        _state.update { it.copy(isGracePeriodActive = false, gracePeriodRemainingSeconds = 0) }
        recordingController.stopRecording(StopReason.POWER_DISCONNECTED)
    }

    private suspend fun handleEngineStateChanged(engineState: RecordingState) = mutex.withLock {
        when (engineState) {
            is RecordingState.Error -> {
                cancelGracePeriodInternal()
                _state.update {
                    it.copy(
                        lastBlockedReason = BlockedStartReason.EngineInErrorState(engineState.error.message)
                    )
                }
            }
            is RecordingState.Idle -> {
                if (_state.value.isGracePeriodActive) {
                    cancelGracePeriodInternal()
                }
            }
            is RecordingState.Recording -> {
                // If recording was successfully initiated, clear any previous blocked reason
                if (_state.value.lastBlockedReason !is BlockedStartReason.ManualOverrideActive) {
                    _state.update { it.copy(lastBlockedReason = null) }
                }
            }
            else -> Unit
        }
    }

    private suspend fun evaluateAutoStart() {
        if (!preferences.isAutoRecordingEnabled) {
            _state.update { it.copy(lastBlockedReason = BlockedStartReason.AutoRecordingDisabled) }
            return
        }

        val engineState = recordingController.state.value
        if (engineState is RecordingState.Recording ||
            engineState is RecordingState.Preparing ||
            engineState is RecordingState.RotatingSegment
        ) {
            // Already active; do not create duplicate sessions
            return
        }

        if (preferences.isManualStopOverrideActive) {
            _state.update { it.copy(lastBlockedReason = BlockedStartReason.ManualOverrideActive) }
            return
        }

        val blockedReason = permissionChecker.getBlockedReason()
        if (blockedReason != null) {
            _state.update { it.copy(lastBlockedReason = blockedReason) }
            return
        }

        if (engineState is RecordingState.Error) {
            _state.update {
                it.copy(lastBlockedReason = BlockedStartReason.EngineInErrorState(engineState.error.message))
            }
            return
        }

        // Permitted: initiate auto-recording session
        _state.update { it.copy(lastBlockedReason = null) }
        recordingController.startRecording(
            trigger = RecordingTrigger.POWER_CONNECTED,
            configuration = RecordingConfiguration()
        )
    }

    /**
     * User explicitly commands recording to stop (via UI or notification).
     * Prevents automatic restart while power remains continuously connected.
     */
    suspend fun onUserManualStop() = mutex.withLock {
        cancelGracePeriodInternal()
        preferences.isManualStopOverrideActive = true
        _state.update {
            it.copy(
                isManualOverrideActive = true,
                lastBlockedReason = BlockedStartReason.ManualOverrideActive
            )
        }
        recordingController.stopRecording(StopReason.USER_REQUESTED)
    }

    /**
     * User explicitly commands recording to start (via UI).
     * Clears any active manual override.
     */
    suspend fun onUserManualStart(config: RecordingConfiguration = RecordingConfiguration()) = mutex.withLock {
        cancelGracePeriodInternal()
        preferences.isManualStopOverrideActive = false
        _state.update {
            it.copy(
                isManualOverrideActive = false,
                lastBlockedReason = null
            )
        }
        recordingController.startRecording(RecordingTrigger.MANUAL, config)
    }

    /**
     * Updates auto-recording enabled preference.
     */
    suspend fun setAutoRecordingEnabled(enabled: Boolean) = mutex.withLock {
        preferences.isAutoRecordingEnabled = enabled
        if (!enabled) {
            cancelGracePeriodInternal()
            _state.update { it.copy(lastBlockedReason = BlockedStartReason.AutoRecordingDisabled) }
        } else {
            if (_state.value.isPowerConnected &&
                recordingController.state.value is RecordingState.Idle &&
                !preferences.isManualStopOverrideActive
            ) {
                evaluateAutoStart()
            }
        }
    }

    /**
     * Updates disconnect grace period in seconds.
     */
    fun setGracePeriodSeconds(seconds: Int) {
        preferences.disconnectGracePeriodSeconds = seconds.coerceAtLeast(0)
    }

    private fun cancelGracePeriodInternal() {
        activeGraceTask?.cancel()
        activeGraceTask = null
        _state.update {
            it.copy(
                isGracePeriodActive = false,
                gracePeriodRemainingSeconds = 0
            )
        }
    }
}
