package com.cardashcam.app.domain.controller

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.contracts.RecordingController
import com.cardashcam.app.domain.contracts.RecordingMetadataRepository
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.statemachine.RecordingStateMachine
import com.cardashcam.app.domain.statemachine.TransitionResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Thread-safe coordinator implementing RecordingController.
 * Bridges asynchronous domain operations and the pure state machine.
 */
class RecordingCoordinator(
    private val stateMachine: RecordingStateMachine = RecordingStateMachine(),
    private val metadataRepository: RecordingMetadataRepository? = null,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = { System.currentTimeMillis() }
) : RecordingController {

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    override val state: StateFlow<RecordingState> = _state.asStateFlow()

    private val mutex = Mutex()

    override val activeSession: RecordingSession?
        get() = when (val s = _state.value) {
            is RecordingState.Preparing -> s.session
            is RecordingState.Recording -> s.session
            is RecordingState.RotatingSegment -> s.session
            is RecordingState.Stopping -> s.session
            else -> null
        }

    override suspend fun startRecording(
        trigger: RecordingTrigger,
        configuration: RecordingConfiguration
    ): AppResult<RecordingSession> = mutex.withLock {
        val currentState = _state.value
        val newSessionId = idGenerator()
        val event = RecordingEvent.StartCommand(
            sessionId = newSessionId,
            trigger = trigger,
            configuration = configuration,
            timestampUtc = clock()
        )

        when (val result = stateMachine.transition(currentState, event)) {
            is TransitionResult.Success -> {
                _state.value = result.newState
                val session = (result.newState as? RecordingState.Preparing)?.session
                    ?: return AppResult.Failure(AppError.ConfigurationError("Failed to initialize session."))
                metadataRepository?.saveSession(session)
                AppResult.Success(session)
            }
            is TransitionResult.Rejected -> {
                AppResult.Failure(AppError.InvalidStateTransition(currentState::class.simpleName ?: "Unknown", event::class.simpleName ?: "Unknown"))
            }
        }
    }

    override suspend fun stopRecording(reason: StopReason): AppResult<Unit> = mutex.withLock {
        val currentState = _state.value
        val event = RecordingEvent.StopCommand(reason = reason, timestampUtc = clock())
        when (val result = stateMachine.transition(currentState, event)) {
            is TransitionResult.Success -> {
                _state.value = result.newState
                AppResult.Success(Unit)
            }
            is TransitionResult.Rejected -> {
                AppResult.Failure(AppError.InvalidStateTransition(currentState::class.simpleName ?: "Unknown", event::class.simpleName ?: "Unknown"))
            }
        }
    }

    override suspend fun rotateSegment(): AppResult<Unit> = mutex.withLock {
        val currentState = _state.value
        val sessionId = activeSession?.id
            ?: return AppResult.Failure(AppError.InvalidStateTransition("NoSession", "RotateSegment"))
        val event = RecordingEvent.RotateSegmentCommand(sessionId = sessionId)
        when (val result = stateMachine.transition(currentState, event)) {
            is TransitionResult.Success -> {
                _state.value = result.newState
                AppResult.Success(Unit)
            }
            is TransitionResult.Rejected -> {
                AppResult.Failure(AppError.InvalidStateTransition(currentState::class.simpleName ?: "Unknown", event::class.simpleName ?: "Unknown"))
            }
        }
    }

    override suspend fun protectActiveSegment(): AppResult<Unit> = mutex.withLock {
        val currentState = _state.value
        if (currentState is RecordingState.Recording) {
            val protectedSegment = currentState.activeSegment.withProtected(true)
            _state.value = currentState.copy(activeSegment = protectedSegment)
            metadataRepository?.markSegmentProtected(protectedSegment.id, true)
            AppResult.Success(Unit)
        } else if (currentState is RecordingState.RotatingSegment) {
            val protectedSegment = currentState.finalizingSegment.withProtected(true)
            _state.value = currentState.copy(finalizingSegment = protectedSegment)
            metadataRepository?.markSegmentProtected(protectedSegment.id, true)
            AppResult.Success(Unit)
        } else {
            AppResult.Failure(AppError.ConfigurationError("No active segment available to protect in state ${currentState::class.simpleName}"))
        }
    }

    override suspend fun handlePipelineEvent(event: RecordingEvent): AppResult<Unit> = mutex.withLock {
        val currentState = _state.value
        when (val result = stateMachine.transition(currentState, event)) {
            is TransitionResult.Success -> {
                _state.value = result.newState
                AppResult.Success(Unit)
            }
            is TransitionResult.Rejected -> {
                AppResult.Failure(AppError.InvalidStateTransition(currentState::class.simpleName ?: "Unknown", event::class.simpleName ?: "Unknown"))
            }
        }
    }

    override suspend fun acknowledgeError(): AppResult<Unit> = mutex.withLock {
        val currentState = _state.value
        val event = RecordingEvent.AcknowledgeError
        when (val result = stateMachine.transition(currentState, event)) {
            is TransitionResult.Success -> {
                _state.value = result.newState
                AppResult.Success(Unit)
            }
            is TransitionResult.Rejected -> {
                AppResult.Failure(AppError.InvalidStateTransition(currentState::class.simpleName ?: "Unknown", event::class.simpleName ?: "Unknown"))
            }
        }
    }
}
