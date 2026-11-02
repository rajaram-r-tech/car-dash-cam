package com.cardashcam.app.domain.statemachine

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.*

/**
 * Side effects triggered by state transitions to be performed by external adapters.
 */
sealed interface DomainSideEffect {
    data class StartPipeline(val session: RecordingSession) : DomainSideEffect
    data class AbortPreparation(val sessionId: String) : DomainSideEffect
    data class FinalizeActiveSegment(val session: RecordingSession, val segment: VideoSegment?, val reason: StopReason) : DomainSideEffect
    data class RotateOutput(val session: RecordingSession, val currentSegment: VideoSegment, val nextSequenceNumber: Int) : DomainSideEffect
    data class PublishFinalizedSegment(val segment: VideoSegment) : DomainSideEffect
    data class EmergencyShutdown(val session: RecordingSession, val error: RecordingError) : DomainSideEffect
    data class NotifyRecordingStarted(val session: RecordingSession, val segment: VideoSegment) : DomainSideEffect
    data class NotifyRecordingStopped(val session: RecordingSession) : DomainSideEffect
}

/**
 * Result of attempting a state transition.
 */
sealed interface TransitionResult {
    data class Success(
        val newState: RecordingState,
        val sideEffect: DomainSideEffect? = null
    ) : TransitionResult

    data class Rejected(
        val reason: String,
        val currentState: RecordingState
    ) : TransitionResult
}

/**
 * Pure, deterministic state machine governing the recording lifecycle.
 * Enforces all legal state transitions, invariants, and callback validations.
 */
class RecordingStateMachine {

    fun transition(currentState: RecordingState, event: RecordingEvent): TransitionResult {
        return when (currentState) {
            is RecordingState.Idle -> handleIdle(currentState, event)
            is RecordingState.Preparing -> handlePreparing(currentState, event)
            is RecordingState.Recording -> handleRecording(currentState, event)
            is RecordingState.RotatingSegment -> handleRotating(currentState, event)
            is RecordingState.Stopping -> handleStopping(currentState, event)
            is RecordingState.Error -> handleError(currentState, event)
            is RecordingState.RecoveryRequired -> handleRecoveryRequired(currentState, event)
        }
    }

    private fun handleIdle(state: RecordingState.Idle, event: RecordingEvent): TransitionResult {
        return when (event) {
            is RecordingEvent.StartCommand -> {
                when (val validation = event.configuration.validate()) {
                    is AppResult.Failure -> {
                        TransitionResult.Success(
                            newState = RecordingState.Error(
                                previousSession = null,
                                error = RecordingError.UnsupportedConfiguration(validation.error.message),
                                isRecoverable = true
                            )
                        )
                    }
                    is AppResult.Success -> {
                        val session = RecordingSession(
                            id = event.sessionId,
                            startTimestampUtc = event.timestampUtc,
                            trigger = event.trigger,
                            configuration = event.configuration
                        )
                        TransitionResult.Success(
                            newState = RecordingState.Preparing(session, event.trigger),
                            sideEffect = DomainSideEffect.StartPipeline(session)
                        )
                    }
                }
            }
            is RecordingEvent.StopCommand -> {
                TransitionResult.Rejected("Cannot stop when already in Idle state.", state)
            }
            else -> reject(state, event)
        }
    }

    private fun handlePreparing(state: RecordingState.Preparing, event: RecordingEvent): TransitionResult {
        return when (event) {
            is RecordingEvent.PipelineReady -> {
                if (event.sessionId != state.session.id) {
                    TransitionResult.Rejected(
                        "Stale PipelineReady callback: expected ${state.session.id}, got ${event.sessionId}",
                        state
                    )
                } else {
                    val activeSession = state.session.withIncrementedSegment()
                    TransitionResult.Success(
                        newState = RecordingState.Recording(activeSession, event.initialSegment),
                        sideEffect = DomainSideEffect.NotifyRecordingStarted(activeSession, event.initialSegment)
                    )
                }
            }
            is RecordingEvent.InitializationFailed -> {
                if (event.sessionId != state.session.id) {
                    TransitionResult.Rejected("Stale InitializationFailed callback: ${event.sessionId}", state)
                } else {
                    val failedSession = state.session.failed(event.error, System.currentTimeMillis())
                    TransitionResult.Success(
                        newState = RecordingState.Error(failedSession, event.error, isRecoverable = true),
                        sideEffect = DomainSideEffect.AbortPreparation(state.session.id)
                    )
                }
            }
            is RecordingEvent.StopCommand -> {
                val stoppedSession = state.session.finalized(event.timestampUtc)
                TransitionResult.Success(
                    newState = RecordingState.Stopping(stoppedSession, null, event.reason),
                    sideEffect = DomainSideEffect.AbortPreparation(state.session.id)
                )
            }
            is RecordingEvent.StartCommand -> {
                TransitionResult.Rejected("Duplicate start command ignored: session ${state.session.id} is already preparing.", state)
            }
            else -> reject(state, event)
        }
    }

    private fun handleRecording(state: RecordingState.Recording, event: RecordingEvent): TransitionResult {
        return when (event) {
            is RecordingEvent.RotateSegmentCommand -> {
                if (event.sessionId != state.session.id) {
                    TransitionResult.Rejected("Stale RotateSegmentCommand for session ${event.sessionId}", state)
                } else {
                    val finalizingSegment = state.activeSegment.markFinalizing()
                    val nextSeq = state.activeSegment.sequenceNumber + 1
                    TransitionResult.Success(
                        newState = RecordingState.RotatingSegment(state.session, finalizingSegment, nextSeq),
                        sideEffect = DomainSideEffect.RotateOutput(state.session, finalizingSegment, nextSeq)
                    )
                }
            }
            is RecordingEvent.StopCommand -> {
                val finalizing = state.activeSegment.markFinalizing()
                TransitionResult.Success(
                    newState = RecordingState.Stopping(state.session, finalizing, event.reason),
                    sideEffect = DomainSideEffect.FinalizeActiveSegment(state.session, finalizing, event.reason)
                )
            }
            is RecordingEvent.FailureOccurred -> {
                if (event.sessionId != null && event.sessionId != state.session.id) {
                    TransitionResult.Rejected("Stale FailureOccurred for session ${event.sessionId}", state)
                } else {
                    val failedSession = state.session.failed(event.error, System.currentTimeMillis())
                    TransitionResult.Success(
                        newState = RecordingState.Error(failedSession, event.error, isRecoverable = true),
                        sideEffect = DomainSideEffect.EmergencyShutdown(state.session, event.error)
                    )
                }
            }
            is RecordingEvent.StartCommand -> {
                TransitionResult.Rejected("Duplicate start command ignored: recording is actively in progress.", state)
            }
            else -> reject(state, event)
        }
    }

    private fun handleRotating(state: RecordingState.RotatingSegment, event: RecordingEvent): TransitionResult {
        return when (event) {
            is RecordingEvent.SegmentRotated -> {
                if (event.sessionId != state.session.id) {
                    TransitionResult.Rejected("Stale SegmentRotated for session ${event.sessionId}", state)
                } else {
                    val updatedSession = state.session.withIncrementedSegment()
                    TransitionResult.Success(
                        newState = RecordingState.Recording(updatedSession, event.nextSegment),
                        sideEffect = DomainSideEffect.PublishFinalizedSegment(event.finalizedSegment)
                    )
                }
            }
            is RecordingEvent.StopCommand -> {
                TransitionResult.Success(
                    newState = RecordingState.Stopping(state.session, state.finalizingSegment, event.reason),
                    sideEffect = DomainSideEffect.FinalizeActiveSegment(state.session, state.finalizingSegment, event.reason)
                )
            }
            is RecordingEvent.FailureOccurred -> {
                val failedSession = state.session.failed(event.error, System.currentTimeMillis())
                TransitionResult.Success(
                    newState = RecordingState.Error(failedSession, event.error, isRecoverable = true),
                    sideEffect = DomainSideEffect.EmergencyShutdown(state.session, event.error)
                )
            }
            else -> reject(state, event)
        }
    }

    private fun handleStopping(state: RecordingState.Stopping, event: RecordingEvent): TransitionResult {
        return when (event) {
            is RecordingEvent.FinalizationCompleted -> {
                if (event.sessionId != state.session.id) {
                    TransitionResult.Rejected("Stale FinalizationCompleted callback: ${event.sessionId}", state)
                } else {
                    val finalizedSession = state.session.finalized(System.currentTimeMillis())
                    TransitionResult.Success(
                        newState = RecordingState.Idle,
                        sideEffect = DomainSideEffect.NotifyRecordingStopped(finalizedSession)
                    )
                }
            }
            is RecordingEvent.StopCommand -> {
                TransitionResult.Rejected("Duplicate stop command ignored: session ${state.session.id} is already stopping.", state)
            }
            is RecordingEvent.FailureOccurred -> {
                TransitionResult.Success(
                    newState = RecordingState.Error(state.session, event.error, isRecoverable = true)
                )
            }
            else -> reject(state, event)
        }
    }

    private fun handleError(state: RecordingState.Error, event: RecordingEvent): TransitionResult {
        return when (event) {
            is RecordingEvent.AcknowledgeError -> {
                TransitionResult.Success(newState = RecordingState.Idle)
            }
            is RecordingEvent.StartCommand -> {
                TransitionResult.Rejected("Cannot start recording from Error state without acknowledging the error.", state)
            }
            else -> reject(state, event)
        }
    }

    private fun handleRecoveryRequired(state: RecordingState.RecoveryRequired, event: RecordingEvent): TransitionResult {
        return when (event) {
            is RecordingEvent.RecoveryCompleted -> {
                TransitionResult.Success(newState = RecordingState.Idle)
            }
            else -> reject(state, event)
        }
    }

    private fun reject(state: RecordingState, event: RecordingEvent): TransitionResult {
        return TransitionResult.Rejected(
            reason = "Illegal transition: state ${state::class.simpleName} does not accept event ${event::class.simpleName}",
            currentState = state
        )
    }
}
