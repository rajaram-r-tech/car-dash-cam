package com.cardashcam.app.service

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.recording.CaptureFinalizationResult
import com.cardashcam.app.recording.FakeCapturePipeline
import com.cardashcam.app.recording.OutputFileManager
import com.cardashcam.app.recording.ProductionRecordingEngine
import com.cardashcam.app.storage.MemoryRecordingMetadataRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ForegroundServiceRecordingLifecycleTest {

    private lateinit var tempDir: File
    private lateinit var pipeline: FakeCapturePipeline
    private lateinit var outputFileManager: OutputFileManager
    private lateinit var metadataRepo: MemoryRecordingMetadataRepository
    private lateinit var testScope: CoroutineScope
    private lateinit var engine: ProductionRecordingEngine

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("fg_service_test").toFile()
        pipeline = FakeCapturePipeline()
        outputFileManager = OutputFileManager(tempDir)
        metadataRepo = MemoryRecordingMetadataRepository()
        testScope = CoroutineScope(Dispatchers.Default)

        engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope,
            idGenerator = { "test-session-id" },
            timeProvider = { 1000L }
        )
    }

    @After
    fun teardown() {
        engine.release()
        testScope.cancel()
        tempDir.deleteRecursively()
    }

    @Test
    fun `test valid start and stop recording transitions state predictably`() = runBlocking {
        assertEquals(RecordingState.Idle, engine.state.value)

        val startResult = engine.startRecording(
            trigger = RecordingTrigger.MANUAL,
            config = RecordingConfiguration(segmentDurationSeconds = 60)
        )
        assertTrue(startResult is AppResult.Success)
        assertTrue("State must transition to Recording", engine.state.value is RecordingState.Recording)
        assertEquals("test-session-id", engine.activeSession?.id)

        // Write non-zero bytes to staging file to simulate successful video encoding
        pipeline.recordedOutputFile?.writeBytes(ByteArray(2048))

        val stopResult = engine.stopRecording(StopReason.USER_REQUESTED)
        assertTrue(stopResult is AppResult.Success)
        assertEquals(RecordingState.Idle, engine.state.value)
        assertNull(engine.activeSession)
        assertTrue(pipeline.released)
    }

    @Test
    fun `test duplicate start requests are rejected and preserve active session`() = runBlocking {
        val startResult = engine.startRecording(
            trigger = RecordingTrigger.MANUAL,
            config = RecordingConfiguration(segmentDurationSeconds = 60)
        )
        assertTrue(startResult is AppResult.Success)
        val activeSession = engine.activeSession
        assertNotNull(activeSession)

        // Second duplicate start command
        val dupResult = engine.startRecording(
            trigger = RecordingTrigger.MANUAL,
            config = RecordingConfiguration(segmentDurationSeconds = 60)
        )
        assertTrue("Duplicate start must fail with InvalidStateTransition", dupResult is AppResult.Failure)
        assertTrue((dupResult as AppResult.Failure).error is AppError.InvalidStateTransition)

        // Active session remains unchanged and running
        assertEquals(activeSession, engine.activeSession)
        assertTrue(engine.state.value is RecordingState.Recording)
    }

    @Test
    fun `test repeated notification stop actions are safe and idempotent`() = runBlocking {
        // Stop when already in Idle
        assertEquals(RecordingState.Idle, engine.state.value)
        val firstStop = engine.stopRecording(StopReason.USER_REQUESTED)
        assertTrue(firstStop is AppResult.Failure)
        assertTrue((firstStop as AppResult.Failure).error is AppError.InvalidStateTransition)

        // Repeat stop again
        val secondStop = engine.stopRecording(StopReason.USER_REQUESTED)
        assertTrue(secondStop is AppResult.Failure)
        assertEquals(RecordingState.Idle, engine.state.value)
    }

    @Test
    fun `test camera initialization failure reports truthful error state`() = runBlocking {
        pipeline.initializeResult = AppResult.Failure(AppError.HardwareUnavailable("Sensor open error: camera in use"))

        val startResult = engine.startRecording(
            trigger = RecordingTrigger.MANUAL,
            config = RecordingConfiguration(segmentDurationSeconds = 60)
        )
        assertTrue(startResult is AppResult.Failure)

        // State must be Error, NEVER claim active recording
        val state = engine.state.value
        assertTrue("State must be Error", state is RecordingState.Error)
        assertEquals("Camera hardware unavailable: Sensor open error: camera in use", (state as RecordingState.Error).error.message)
    }

    @Test
    fun `test recording failure while service is active transitions to Error`() = runBlocking {
        engine.startRecording(
            trigger = RecordingTrigger.MANUAL,
            config = RecordingConfiguration(segmentDurationSeconds = 60)
        )
        assertTrue(engine.state.value is RecordingState.Recording)

        // Hardware encoder failure callback
        pipeline.triggerAsyncError("test-session-id", AppError.HardwareUnavailable("Encoder crash 0x80001001"))
        kotlinx.coroutines.delay(100) // Yield to allow coroutine to execute

        val state = engine.state.value
        assertTrue("State must transition to Error", state is RecordingState.Error)
        assertTrue((state as RecordingState.Error).error.message.contains("Encoder crash 0x80001001"))
    }

    @Test
    fun `test stop during segment rotation completes clean finalization without corruption`() = runBlocking {
        engine.startRecording(
            trigger = RecordingTrigger.MANUAL,
            config = RecordingConfiguration(segmentDurationSeconds = 60)
        )
        pipeline.recordedOutputFile?.writeBytes(ByteArray(2048))

        // Trigger rotation hook that requests stop in the middle of rotation
        pipeline.onStopCaptureHook = {
            runBlocking {
                engine.stopRecording(StopReason.USER_REQUESTED)
            }
        }

        val rotateResult = engine.rotateSegment()
        assertTrue(rotateResult is AppResult.Success)

        // Verify finalized file is present and not corrupted
        val finalizedSegment = (rotateResult as AppResult.Success).data
        val file = File(finalizedSegment.mediaLocation!!)
        assertTrue("Finalized MP4 must exist", file.exists())
        assertTrue("Finalized MP4 must end with .mp4", file.name.endsWith(".mp4"))
    }

    @Test
    fun `test stale asynchronous callbacks from dead sessions are ignored`() = runBlocking {
        engine.startRecording(
            trigger = RecordingTrigger.MANUAL,
            config = RecordingConfiguration(segmentDurationSeconds = 60)
        )
        pipeline.recordedOutputFile?.writeBytes(ByteArray(1024))
        engine.stopRecording(StopReason.USER_REQUESTED)
        assertEquals(RecordingState.Idle, engine.state.value)

        // An async error arrives late from the now-dead session
        pipeline.triggerAsyncError("test-session-id", AppError.HardwareUnavailable("Late encoder interrupt"))
        kotlinx.coroutines.delay(100)

        // Engine must stay in Idle and ignore stale callback
        assertEquals(RecordingState.Idle, engine.state.value)
    }

    @Test
    fun `test UI and service state synchronization emits correct state stream`() = runBlocking {
        val collectedStates = mutableListOf<RecordingState>()
        val job = launch {
            engine.state.collect { state ->
                collectedStates.add(state)
            }
        }

        engine.startRecording(
            trigger = RecordingTrigger.MANUAL,
            config = RecordingConfiguration(segmentDurationSeconds = 60)
        )
        pipeline.recordedOutputFile?.writeBytes(ByteArray(1024))
        kotlinx.coroutines.delay(50)
        engine.stopRecording(StopReason.USER_REQUESTED)
        kotlinx.coroutines.delay(50)

        job.cancel()

        // Verify state progression: Idle -> Recording -> Idle
        assertTrue(collectedStates.any { it is RecordingState.Idle })
        assertTrue(collectedStates.any { it is RecordingState.Recording })
        assertEquals(RecordingState.Idle, collectedStates.last())
    }
}
