package com.cardashcam.app.recording

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.statemachine.RecordingStateMachine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class ProductionRecordingEngineTest {

    private lateinit var tempDir: File
    private lateinit var outputFileManager: OutputFileManager
    private lateinit var fakePipeline: FakeCapturePipeline
    private lateinit var engine: ProductionRecordingEngine

    @Before
    fun setUp() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "engine_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        outputFileManager = OutputFileManager(tempDir)
        fakePipeline = FakeCapturePipeline()

        engine = ProductionRecordingEngine(
            capturePipeline = fakePipeline,
            outputFileManager = outputFileManager,
            stateMachine = RecordingStateMachine(),
            coroutineScope = CoroutineScope(Dispatchers.Unconfined),
            rotationTimer = NoOpRotationTimer,
            idGenerator = { "session-123" },
            timeProvider = { 1000L }
        )
    }

    @After
    fun tearDown() {
        engine.release()
        tempDir.deleteRecursively()
    }

    // 1. Successful start and stop
    @Test
    fun scenario01_successfulStartAndStop() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(2048) { 1 })
        }

        val startResult = engine.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        assertTrue(startResult is AppResult.Success)
        val session = (startResult as AppResult.Success).data
        assertEquals("session-123", session.id)

        val currentState = engine.state.value
        assertTrue("State must be Recording", currentState is RecordingState.Recording)
        assertEquals(0, engine.activeSegment?.sequenceNumber)

        val stopResult = engine.stopRecording(StopReason.USER_REQUESTED)
        assertTrue(stopResult is AppResult.Success)
        val finalizedSegment = (stopResult as AppResult.Success).data
        assertNotNull(finalizedSegment)
        assertEquals(SegmentStatus.COMPLETED, finalizedSegment?.status)
        assertTrue(finalizedSegment?.mediaLocation?.endsWith(".mp4") == true)
        assertFalse(finalizedSegment?.mediaLocation?.endsWith(".tmp.mp4") == true)
        assertTrue(engine.state.value is RecordingState.Idle)
        assertTrue(fakePipeline.released)
    }

    // 2. Duplicate start requests
    @Test
    fun scenario02_duplicateStartRequests() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }

        val start1 = engine.startRecording()
        assertTrue(start1 is AppResult.Success)
        assertTrue(engine.state.value is RecordingState.Recording)

        val start2 = engine.startRecording()
        assertTrue("Duplicate start must fail", start2 is AppResult.Failure)
        assertTrue(engine.state.value is RecordingState.Recording)
    }

    // 3. Stop during preparation
    @Test
    fun scenario03_stopDuringPreparation() = runBlocking {
        var startResult: AppResult<RecordingSession>? = null

        fakePipeline.onStartCaptureHook = {
            runBlocking {
                val stopResult = engine.stopRecording(StopReason.USER_REQUESTED)
                assertTrue(stopResult is AppResult.Success)
            }
        }

        startResult = engine.startRecording()
        assertTrue("Start must be cancelled or aborted", startResult is AppResult.Failure)
        assertTrue(engine.state.value is RecordingState.Idle)
        assertNull(engine.activeSession)
        assertTrue(fakePipeline.released)
    }

    // 4. Duplicate stop requests
    @Test
    fun scenario04_duplicateStopRequests() = runBlocking {
        // Attempt stop while Idle
        val stopWhileIdle = engine.stopRecording(StopReason.USER_REQUESTED)
        assertTrue("Stop while Idle must fail", stopWhileIdle is AppResult.Failure)

        // Start and stop cleanly
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }
        engine.startRecording()
        val stop1 = engine.stopRecording()
        assertTrue(stop1 is AppResult.Success)

        // Attempt second stop
        val stop2 = engine.stopRecording()
        assertTrue("Duplicate stop must fail", stop2 is AppResult.Failure)
    }

    // 5. Camera initialization failure
    @Test
    fun scenario05_cameraInitializationFailure() = runBlocking {
        fakePipeline.initializeResult = AppResult.Failure(AppError.HardwareUnavailable("Camera sensor unallocated"))

        val result = engine.startRecording()
        assertTrue(result is AppResult.Failure)
        assertTrue("State must be Error", engine.state.value is RecordingState.Error)
        val errorState = engine.state.value as RecordingState.Error
        assertTrue(errorState.error is RecordingError.CameraUnavailable)
        assertTrue(fakePipeline.released)
        assertNull(engine.activeSession)
    }

    // 6. Encoder startup failure
    @Test
    fun scenario06_encoderStartupFailure() = runBlocking {
        fakePipeline.startCaptureResult = AppResult.Failure(AppError.HardwareUnavailable("Encoder configuration failed"))

        val result = engine.startRecording()
        assertTrue(result is AppResult.Failure)
        assertTrue("State must be Error", engine.state.value is RecordingState.Error)
        val errorState = engine.state.value as RecordingState.Error
        assertTrue(errorState.error is RecordingError.EncoderInitializationFailed)
        assertTrue(fakePipeline.released)
        assertNull(engine.activeSession)
    }

    // 7. Capture failure during recording
    @Test
    fun scenario07_captureFailureDuringRecording() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }
        val startResult = engine.startRecording()
        assertTrue(startResult is AppResult.Success)
        assertTrue(engine.state.value is RecordingState.Recording)

        // Simulate async hardware error during recording
        fakePipeline.triggerAsyncError("session-123", AppError.HardwareUnavailable("Hardware codec fatal fault"))

        assertTrue("State must transition to Error", engine.state.value is RecordingState.Error)
        val errorState = engine.state.value as RecordingState.Error
        assertTrue(errorState.error is RecordingError.EncoderInitializationFailed)
        assertTrue(fakePipeline.released)
    }

    // 8. Finalization failure
    @Test
    fun scenario08_finalizationFailure() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }
        engine.startRecording()
        fakePipeline.stopCaptureResult = AppResult.Failure(AppError.HardwareUnavailable("Muxer close failed"))

        val stopResult = engine.stopRecording()
        assertTrue("Stop must report failure", stopResult is AppResult.Failure)
        assertTrue("State must transition to Error", engine.state.value is RecordingState.Error)
        assertTrue(fakePipeline.released)
    }

    // 9. Stale callback from an earlier session
    @Test
    fun scenario09_staleCallbackFromEarlierSession() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }
        engine.startRecording()
        engine.stopRecording()

        // Start session 2
        var session2Id = "session-456"
        val engine2 = ProductionRecordingEngine(
            capturePipeline = fakePipeline,
            outputFileManager = outputFileManager,
            stateMachine = RecordingStateMachine(),
            coroutineScope = CoroutineScope(Dispatchers.Unconfined),
            rotationTimer = NoOpRotationTimer,
            idGenerator = { session2Id },
            timeProvider = { 2000L }
        )
        val start2 = engine2.startRecording()
        assertTrue(start2 is AppResult.Success)
        assertTrue(engine2.state.value is RecordingState.Recording)

        // Trigger asynchronous error using session 1 ID (stale!)
        fakePipeline.triggerAsyncError("session-123", AppError.HardwareUnavailable("Stale error"))

        // session 2 state must remain Recording
        assertTrue("Stale callback must be ignored", engine2.state.value is RecordingState.Recording)
        assertEquals(session2Id, engine2.activeSession?.id)
        engine2.release()
    }

    // 10. Resource cleanup after failure
    @Test
    fun scenario10_resourceCleanupAfterFailure() = runBlocking {
        fakePipeline.initializeResult = AppResult.Failure(AppError.HardwareUnavailable("Camera in use"))

        engine.startRecording()
        assertTrue(fakePipeline.released)

        // Verify staging directory has no lingering staging files
        val files = tempDir.listFiles() ?: emptyArray()
        val stagingFiles = files.filter { it.name.endsWith(OutputFileManager.STAGING_SUFFIX) }
        assertTrue("Staging files must be cleaned up", stagingFiles.isEmpty())
    }

    // 11. Invalid state transitions
    @Test
    fun scenario11_invalidStateTransitions() = runBlocking {
        fakePipeline.initializeResult = AppResult.Failure(AppError.HardwareUnavailable("Camera init fail"))
        engine.startRecording()
        assertTrue(engine.state.value is RecordingState.Error)

        // Attempt start while in Error state without acknowledging
        val startInError = engine.startRecording()
        assertTrue("Start in Error state must fail", startInError is AppResult.Failure)

        // Acknowledge error
        val ackResult = engine.acknowledgeError()
        assertTrue(ackResult is AppResult.Success)
        assertTrue("State must return to Idle", engine.state.value is RecordingState.Idle)

        // Now start should work if pipeline recovers
        fakePipeline.initializeResult = AppResult.Success(Unit)
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }
        val startAfterAck = engine.startRecording()
        assertTrue("Start after ack must succeed", startAfterAck is AppResult.Success)
        assertTrue(engine.state.value is RecordingState.Recording)
    }

    // 12. Confirmation that a failed or incomplete output is not reported as a successful recording
    @Test
    fun scenario12_incompleteOutputNotReportedAsSuccessful() = runBlocking {
        // Output file is left empty (0 bytes)
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.createNewFile() // 0 bytes
        }
        fakePipeline.stopCaptureResult = AppResult.Success(
            CaptureFinalizationResult(
                file = File(tempDir, "sample.tmp.mp4"),
                fileSizeBytes = 0L,
                durationMs = 0L,
                isSuccessful = false
            )
        )

        engine.startRecording()
        val stopResult = engine.stopRecording()

        assertTrue("Zero byte or unsuccessful file must fail stop", stopResult is AppResult.Failure)
        assertNull("Last finalized segment must not be recorded", engine.lastFinalizedSegment)
        assertTrue("State must be Error", engine.state.value is RecordingState.Error)

        // Check that any file created is renamed to .corrupted.mp4
        val files = tempDir.listFiles() ?: emptyArray()
        val corruptedFiles = files.filter { it.name.endsWith(OutputFileManager.CORRUPT_SUFFIX) }
        assertTrue("Corrupted file must be created", corruptedFiles.isNotEmpty())
    }
}
