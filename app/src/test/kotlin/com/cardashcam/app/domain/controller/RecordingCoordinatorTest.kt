package com.cardashcam.app.domain.controller

import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.contracts.RecordingMetadataRepository
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.usecases.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class RecordingCoordinatorTest {

    private lateinit var coordinator: RecordingCoordinator
    private lateinit var fakeRepository: FakeRecordingMetadataRepository

    private val fixedSessionId = "coord-sess-001"
    private val fixedTimestamp = 1700000000000L

    @Before
    fun setUp() {
        fakeRepository = FakeRecordingMetadataRepository()
        coordinator = RecordingCoordinator(
            metadataRepository = fakeRepository,
            idGenerator = { fixedSessionId },
            clock = { fixedTimestamp }
        )
    }

    @Test
    fun startRecordingUseCase_success_persistsSessionAndSetsPreparing() = runBlocking {
        val useCase = StartRecordingUseCase(coordinator)
        val result = useCase(RecordingTrigger.MANUAL, RecordingConfiguration())

        assertTrue(result is AppResult.Success)
        val session = (result as AppResult.Success).data
        assertEquals(fixedSessionId, session.id)

        assertTrue(coordinator.state.value is RecordingState.Preparing)
        assertEquals(1, fakeRepository.sessions.size)
        assertEquals(fixedSessionId, fakeRepository.sessions[0].id)
    }

    @Test
    fun fullRecordingFlow_startToRotateToStop() = runBlocking {
        // 1. Start recording
        coordinator.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        assertTrue(coordinator.state.value is RecordingState.Preparing)

        // 2. Hardware reports pipeline ready
        val segment1 = VideoSegment("seg-1", fixedSessionId, 1, fixedTimestamp)
        coordinator.handlePipelineEvent(RecordingEvent.PipelineReady(fixedSessionId, segment1))
        assertTrue(coordinator.state.value is RecordingState.Recording)
        assertEquals(1, (coordinator.state.value as RecordingState.Recording).activeSegment.sequenceNumber)

        // 3. Protect active segment
        val protectResult = coordinator.protectActiveSegment()
        assertTrue(protectResult is AppResult.Success)
        assertTrue((coordinator.state.value as RecordingState.Recording).activeSegment.isProtected)

        // 4. Rotate segment
        coordinator.rotateSegment()
        assertTrue(coordinator.state.value is RecordingState.RotatingSegment)

        // 5. Hardware reports rotation complete
        val segment2 = VideoSegment("seg-2", fixedSessionId, 2, fixedTimestamp + 60000)
        val finalizedSeg1 = segment1.markCompleted(fixedTimestamp + 60000, "DCIM/seg1.mp4", 1000L, 60000L)
        coordinator.handlePipelineEvent(RecordingEvent.SegmentRotated(fixedSessionId, segment2, finalizedSeg1))
        assertTrue(coordinator.state.value is RecordingState.Recording)
        assertEquals(2, (coordinator.state.value as RecordingState.Recording).activeSegment.sequenceNumber)

        // 6. Stop recording
        coordinator.stopRecording(StopReason.USER_REQUESTED)
        assertTrue(coordinator.state.value is RecordingState.Stopping)

        // 7. Hardware reports finalization complete
        coordinator.handlePipelineEvent(RecordingEvent.FinalizationCompleted(fixedSessionId))
        assertTrue(coordinator.state.value is RecordingState.Idle)
    }

    @Test
    fun duplicateStart_isRejectedAndStatePreserved() = runBlocking {
        coordinator.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        assertTrue(coordinator.state.value is RecordingState.Preparing)

        val duplicateResult = coordinator.startRecording(RecordingTrigger.POWER_CONNECTED, RecordingConfiguration())
        assertTrue(duplicateResult is AppResult.Failure)
        assertTrue(coordinator.state.value is RecordingState.Preparing)
    }

    @Test
    fun staleCallback_fromDifferentSession_isRejected() = runBlocking {
        coordinator.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        val staleEvent = RecordingEvent.PipelineReady("other-session-id", VideoSegment("seg-x", "other", 1, 1000L))

        val result = coordinator.handlePipelineEvent(staleEvent)
        assertTrue(result is AppResult.Failure)
        assertTrue(coordinator.state.value is RecordingState.Preparing) // unchanged
    }

    @Test
    fun errorState_canBeAcknowledgedToReturnToIdle() = runBlocking {
        coordinator.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        coordinator.handlePipelineEvent(
            RecordingEvent.InitializationFailed(fixedSessionId, RecordingError.CameraUnavailable("Busy"))
        )
        assertTrue(coordinator.state.value is RecordingState.Error)

        val ackResult = coordinator.acknowledgeError()
        assertTrue(ackResult is AppResult.Success)
        assertTrue(coordinator.state.value is RecordingState.Idle)
    }

    private class FakeRecordingMetadataRepository : RecordingMetadataRepository {
        val sessions = mutableListOf<RecordingSession>()
        val segments = mutableListOf<VideoSegment>()
        val protectedSegmentIds = mutableSetOf<String>()

        override suspend fun saveSession(session: RecordingSession): AppResult<Unit> {
            sessions.add(session)
            return AppResult.Success(Unit)
        }

        override suspend fun saveSegment(segment: VideoSegment): AppResult<Unit> {
            segments.add(segment)
            return AppResult.Success(Unit)
        }

        override suspend fun markSegmentProtected(segmentId: String, isProtected: Boolean): AppResult<Unit> {
            if (isProtected) protectedSegmentIds.add(segmentId) else protectedSegmentIds.remove(segmentId)
            return AppResult.Success(Unit)
        }

        override suspend fun getSession(sessionId: String): AppResult<RecordingSession?> {
            return AppResult.Success(sessions.find { it.id == sessionId })
        }

        override suspend fun getSegmentsForSession(sessionId: String): AppResult<List<VideoSegment>> {
            return AppResult.Success(segments.filter { it.sessionId == sessionId })
        }

        override suspend fun getActiveSession(): AppResult<RecordingSession?> {
            return AppResult.Success(sessions.find { it.isActive })
        }

        override suspend fun getOldestEligibleSegments(limit: Int): AppResult<List<VideoSegment>> {
            return AppResult.Success(emptyList())
        }
    }
}
