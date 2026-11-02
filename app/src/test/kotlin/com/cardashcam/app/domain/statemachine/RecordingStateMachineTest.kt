package com.cardashcam.app.domain.statemachine

import com.cardashcam.app.domain.models.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class RecordingStateMachineTest {

    private lateinit var stateMachine: RecordingStateMachine
    private val testSessionId = "session-123"
    private val testTimestamp = 1700000000000L
    private val validConfig = RecordingConfiguration(
        resolution = VideoResolution.R_1080P,
        frameRate = 30,
        segmentDurationMinutes = 3
    )

    @Before
    fun setUp() {
        stateMachine = RecordingStateMachine()
    }

    private fun createInitialSegment(sessionId: String = testSessionId, seq: Int = 1): VideoSegment {
        return VideoSegment(
            id = "segment-$seq",
            sessionId = sessionId,
            sequenceNumber = seq,
            startTimestampUtc = testTimestamp
        )
    }

    @Test
    fun idle_startCommand_transitionsToPreparing() {
        val event = RecordingEvent.StartCommand(
            sessionId = testSessionId,
            trigger = RecordingTrigger.MANUAL,
            configuration = validConfig,
            timestampUtc = testTimestamp
        )
        val result = stateMachine.transition(RecordingState.Idle, event)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Preparing)
        val preparing = success.newState as RecordingState.Preparing
        assertEquals(testSessionId, preparing.session.id)
        assertEquals(RecordingTrigger.MANUAL, preparing.trigger)
        assertTrue(success.sideEffect is DomainSideEffect.StartPipeline)
    }

    @Test
    fun idle_startCommand_invalidConfig_transitionsToError() {
        val invalidConfig = RecordingConfiguration(frameRate = 120, segmentDurationMinutes = 7)
        val event = RecordingEvent.StartCommand(
            sessionId = testSessionId,
            trigger = RecordingTrigger.MANUAL,
            configuration = invalidConfig,
            timestampUtc = testTimestamp
        )
        val result = stateMachine.transition(RecordingState.Idle, event)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Error)
    }

    @Test
    fun idle_stopCommand_isRejected() {
        val event = RecordingEvent.StopCommand(StopReason.USER_REQUESTED, testTimestamp)
        val result = stateMachine.transition(RecordingState.Idle, event)
        assertTrue(result is TransitionResult.Rejected)
    }

    @Test
    fun preparing_pipelineReady_matchingSession_transitionsToRecording() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig)
        val preparingState = RecordingState.Preparing(session, RecordingTrigger.MANUAL)
        val segment = createInitialSegment()

        val event = RecordingEvent.PipelineReady(testSessionId, segment)
        val result = stateMachine.transition(preparingState, event)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Recording)
        val recording = success.newState as RecordingState.Recording
        assertEquals(1, recording.session.segmentCount)
        assertEquals(segment.id, recording.activeSegment.id)
        assertTrue(success.sideEffect is DomainSideEffect.NotifyRecordingStarted)
    }

    @Test
    fun preparing_pipelineReady_staleSession_isRejected() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig)
        val preparingState = RecordingState.Preparing(session, RecordingTrigger.MANUAL)
        val segment = createInitialSegment("stale-session")

        val event = RecordingEvent.PipelineReady("stale-session", segment)
        val result = stateMachine.transition(preparingState, event)

        assertTrue(result is TransitionResult.Rejected)
    }

    @Test
    fun preparing_initializationFailed_transitionsToError() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig)
        val preparingState = RecordingState.Preparing(session, RecordingTrigger.MANUAL)
        val error = RecordingError.CameraUnavailable("Camera in use by another package")

        val event = RecordingEvent.InitializationFailed(testSessionId, error)
        val result = stateMachine.transition(preparingState, event)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Error)
        val errorState = success.newState as RecordingState.Error
        assertEquals(error, errorState.error)
        assertTrue(success.sideEffect is DomainSideEffect.AbortPreparation)
    }

    @Test
    fun preparing_stopCommand_abortsToStopping() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig)
        val preparingState = RecordingState.Preparing(session, RecordingTrigger.MANUAL)

        val event = RecordingEvent.StopCommand(StopReason.USER_REQUESTED, testTimestamp + 500)
        val result = stateMachine.transition(preparingState, event)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Stopping)
        assertTrue(success.sideEffect is DomainSideEffect.AbortPreparation)
    }

    @Test
    fun preparing_duplicateStartCommand_isRejected() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig)
        val preparingState = RecordingState.Preparing(session, RecordingTrigger.MANUAL)

        val event = RecordingEvent.StartCommand(
            sessionId = "dup-session",
            trigger = RecordingTrigger.MANUAL,
            configuration = validConfig,
            timestampUtc = testTimestamp + 100
        )
        val result = stateMachine.transition(preparingState, event)

        assertTrue(result is TransitionResult.Rejected)
    }

    @Test
    fun recording_rotateSegmentCommand_transitionsToRotating() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig, segmentCount = 1)
        val segment = createInitialSegment(seq = 1)
        val recordingState = RecordingState.Recording(session, segment)

        val event = RecordingEvent.RotateSegmentCommand(testSessionId)
        val result = stateMachine.transition(recordingState, event)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.RotatingSegment)
        val rotating = success.newState as RecordingState.RotatingSegment
        assertEquals(2, rotating.nextSequenceNumber)
        assertEquals(SegmentStatus.FINALIZING, rotating.finalizingSegment.status)
        assertTrue(success.sideEffect is DomainSideEffect.RotateOutput)
    }

    @Test
    fun rotating_segmentRotated_matchingSession_transitionsBackToRecording() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig, segmentCount = 1)
        val finalizingSegment = createInitialSegment(seq = 1).markFinalizing()
        val rotatingState = RecordingState.RotatingSegment(session, finalizingSegment, nextSequenceNumber = 2)

        val nextSegment = createInitialSegment(seq = 2)
        val completedSegment = finalizingSegment.markCompleted(testTimestamp + 60000, "DCIM/CarDashCam/seg1.mp4", 1048576L, 60000L)
        val event = RecordingEvent.SegmentRotated(testSessionId, nextSegment, completedSegment)

        val result = stateMachine.transition(rotatingState, event)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Recording)
        val recording = success.newState as RecordingState.Recording
        assertEquals(2, recording.session.segmentCount)
        assertEquals(2, recording.activeSegment.sequenceNumber)
        assertTrue(success.sideEffect is DomainSideEffect.PublishFinalizedSegment)
    }

    @Test
    fun rotating_segmentRotated_staleSession_isRejected() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig, segmentCount = 1)
        val finalizingSegment = createInitialSegment(seq = 1).markFinalizing()
        val rotatingState = RecordingState.RotatingSegment(session, finalizingSegment, nextSequenceNumber = 2)

        val nextSegment = createInitialSegment(seq = 2)
        val completedSegment = finalizingSegment.markCompleted(testTimestamp + 60000, "location", 100L, 100L)
        val event = RecordingEvent.SegmentRotated("old-session-id", nextSegment, completedSegment)

        val result = stateMachine.transition(rotatingState, event)
        assertTrue(result is TransitionResult.Rejected)
    }

    @Test
    fun recording_stopCommand_transitionsToStopping() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig, segmentCount = 1)
        val segment = createInitialSegment(seq = 1)
        val recordingState = RecordingState.Recording(session, segment)

        val event = RecordingEvent.StopCommand(StopReason.USER_REQUESTED, testTimestamp + 180000)
        val result = stateMachine.transition(recordingState, event)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Stopping)
        val stopping = success.newState as RecordingState.Stopping
        assertEquals(StopReason.USER_REQUESTED, stopping.reason)
        assertEquals(SegmentStatus.FINALIZING, stopping.finalizingSegment?.status)
        assertTrue(success.sideEffect is DomainSideEffect.FinalizeActiveSegment)
    }

    @Test
    fun stopping_finalizationCompleted_matchingSession_transitionsToIdle() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig, segmentCount = 1)
        val stoppingState = RecordingState.Stopping(session, null, StopReason.USER_REQUESTED)

        val event = RecordingEvent.FinalizationCompleted(testSessionId)
        val result = stateMachine.transition(stoppingState, event)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Idle)
        assertTrue(success.sideEffect is DomainSideEffect.NotifyRecordingStopped)
    }

    @Test
    fun stopping_duplicateStopCommand_isRejected() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig, segmentCount = 1)
        val stoppingState = RecordingState.Stopping(session, null, StopReason.USER_REQUESTED)

        val event = RecordingEvent.StopCommand(StopReason.USER_REQUESTED, testTimestamp + 100)
        val result = stateMachine.transition(stoppingState, event)

        assertTrue(result is TransitionResult.Rejected)
    }

    @Test
    fun recording_failureOccurred_transitionsToError() {
        val session = RecordingSession(testSessionId, testTimestamp, null, RecordingTrigger.MANUAL, validConfig, segmentCount = 1)
        val segment = createInitialSegment(seq = 1)
        val recordingState = RecordingState.Recording(session, segment)

        val error = RecordingError.StorageExhausted(500L * 1024 * 1024, 1024L * 1024 * 1024)
        val event = RecordingEvent.FailureOccurred(testSessionId, error)
        val result = stateMachine.transition(recordingState, event)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Error)
        val errorState = success.newState as RecordingState.Error
        assertEquals(error, errorState.error)
        assertTrue(success.sideEffect is DomainSideEffect.EmergencyShutdown)
    }

    @Test
    fun error_acknowledgeError_transitionsToIdle() {
        val errorState = RecordingState.Error(
            previousSession = null,
            error = RecordingError.CameraUnavailable("Disconnected"),
            isRecoverable = true
        )
        val result = stateMachine.transition(errorState, RecordingEvent.AcknowledgeError)

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Idle)
    }

    @Test
    fun error_startCommandWithoutAcknowledge_isRejected() {
        val errorState = RecordingState.Error(
            previousSession = null,
            error = RecordingError.CameraUnavailable("Disconnected"),
            isRecoverable = true
        )
        val event = RecordingEvent.StartCommand(
            sessionId = "new-session",
            trigger = RecordingTrigger.MANUAL,
            configuration = validConfig,
            timestampUtc = testTimestamp
        )
        val result = stateMachine.transition(errorState, event)
        assertTrue(result is TransitionResult.Rejected)
    }

    @Test
    fun recoveryRequired_recoveryCompleted_transitionsToIdle() {
        val recoveryState = RecordingState.RecoveryRequired("orphaned-session-99", "Crash detected")
        val result = stateMachine.transition(recoveryState, RecordingEvent.RecoveryCompleted("orphaned-session-99"))

        assertTrue(result is TransitionResult.Success)
        val success = result as TransitionResult.Success
        assertTrue(success.newState is RecordingState.Idle)
    }
}
