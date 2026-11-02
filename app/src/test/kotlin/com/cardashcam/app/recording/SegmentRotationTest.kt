package com.cardashcam.app.recording

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.statemachine.RecordingStateMachine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class SegmentRotationTest {

    private lateinit var tempDir: File
    private lateinit var outputFileManager: OutputFileManager
    private lateinit var fakePipeline: FakeCapturePipeline
    private lateinit var testTimer: TestRotationTimer
    private lateinit var engine: ProductionRecordingEngine
    private var currentTime = 1_000_000L

    @Before
    fun setUp() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "rotation_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        outputFileManager = OutputFileManager(tempDir)
        fakePipeline = FakeCapturePipeline()
        testTimer = TestRotationTimer()
        currentTime = 1_000_000L

        engine = ProductionRecordingEngine(
            capturePipeline = fakePipeline,
            outputFileManager = outputFileManager,
            stateMachine = RecordingStateMachine(),
            coroutineScope = CoroutineScope(Dispatchers.Unconfined),
            rotationTimer = testTimer,
            idGenerator = { "sess-rot-1" },
            timeProvider = { currentTime }
        )
    }

    @After
    fun tearDown() {
        engine.release()
        tempDir.deleteRecursively()
    }

    // 1. Rotation at the configured duration
    @Test
    fun rotation_atConfiguredDuration_schedulesAndRotates() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(2048) { 1 })
        }

        val config = RecordingConfiguration(segmentDurationSeconds = 180)
        val startResult = engine.startRecording(RecordingTrigger.MANUAL, config)
        assertTrue(startResult is AppResult.Success)

        // Verify timer scheduled for exactly 180,000 ms
        assertEquals(180_000L, testTimer.scheduledDurationMs)

        // Advance simulated time by 180 seconds
        currentTime += 180_000L

        // Trigger rotation via timer
        testTimer.fire()

        // Verify engine is still Recording in the same session
        assertTrue(engine.state.value is RecordingState.Recording)
        assertEquals("sess-rot-1", engine.activeSession?.id)
        assertEquals(1, engine.activeSegment?.sequenceNumber)

        // Verify next rotation is scheduled
        assertEquals(180_000L, testTimer.scheduledDurationMs)
    }

    // 2. Correct segment sequence and continuation
    @Test
    fun rotation_monotonicallyIncreasingSequence() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(2048) { 1 })
        }

        engine.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration(segmentDurationSeconds = 60))
        assertEquals(0, engine.activeSegment?.sequenceNumber)

        currentTime += 60_000L
        val rot1 = engine.rotateSegment()
        assertTrue(rot1 is AppResult.Success)
        assertEquals(0, (rot1 as AppResult.Success).data.sequenceNumber)
        assertEquals(1, engine.activeSegment?.sequenceNumber)

        currentTime += 60_000L
        val rot2 = engine.rotateSegment()
        assertTrue(rot2 is AppResult.Success)
        assertEquals(1, (rot2 as AppResult.Success).data.sequenceNumber)
        assertEquals(2, engine.activeSegment?.sequenceNumber)

        // Outgoing segments published and final segment still active
        assertTrue(engine.state.value is RecordingState.Recording)
    }

    // 3. Accurate finalization status and segment metadata
    @Test
    fun rotation_accurateMetadataAndStatus() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(4096) { 7 })
        }

        engine.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration(segmentDurationSeconds = 180))
        currentTime += 180_000L

        val rotResult = engine.rotateSegment()
        assertTrue(rotResult is AppResult.Success)

        val finalized = (rotResult as AppResult.Success).data
        assertEquals(SegmentStatus.COMPLETED, finalized.status)
        assertTrue(finalized.isFinalized)
        assertEquals(0, finalized.sequenceNumber)
        assertEquals(1_000_000L, finalized.startTimestampUtc)
        assertEquals(1_180_000L, finalized.endTimestampUtc)
        assertEquals(180_000L, finalized.durationMs)
        assertNotNull(finalized.mediaLocation)
        assertTrue(finalized.mediaLocation!!.endsWith(".mp4"))
        assertFalse(finalized.mediaLocation!!.endsWith(".tmp.mp4"))
        assertTrue(File(finalized.mediaLocation!!).exists())
    }

    // 4. Stop before rotation
    @Test
    fun stop_beforeRotation_cancelsTimerAndRejectsRotation() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }

        engine.startRecording()
        assertFalse(testTimer.cancelled)

        val stopResult = engine.stopRecording(StopReason.USER_REQUESTED)
        assertTrue(stopResult is AppResult.Success)
        assertTrue("Timer must be cancelled when stopped", testTimer.cancelled)

        // Attempting rotation after stop should fail
        val rotResult = engine.rotateSegment()
        assertTrue("Rotation after stop must fail", rotResult is AppResult.Failure)
        assertTrue(engine.state.value is RecordingState.Idle)
    }

    // 5. Stop during rotation
    @Test
    fun stop_duringRotation_terminatesCleanly() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }

        engine.startRecording()

        // Hook stopCapture to simulate user calling stopRecording during rotation finalization
        fakePipeline.onStopCaptureHook = {
            runBlocking {
                engine.stopRecording(StopReason.USER_REQUESTED)
            }
        }

        val rotResult = engine.rotateSegment()
        // Outgoing segment was finalized and returned
        assertTrue(rotResult is AppResult.Success)
        // Engine ended up Idle, not continuing to record
        assertTrue(engine.state.value is RecordingState.Idle)
        assertNull(engine.activeSession)
    }

    // 6. Duplicate rotation prevention
    @Test
    fun rotation_duplicateConcurrentCalls_rejected() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }

        engine.startRecording()

        var duplicateResult: AppResult<VideoSegment>? = null
        fakePipeline.onStopCaptureHook = {
            runBlocking {
                // Attempt duplicate rotation while current rotation is in progress (RotatingSegment state)
                duplicateResult = engine.rotateSegment()
            }
        }

        val primaryResult = engine.rotateSegment()
        assertTrue("Primary rotation must succeed", primaryResult is AppResult.Success)
        assertNotNull("Duplicate rotation must be attempted", duplicateResult)
        assertTrue("Duplicate rotation must be rejected", duplicateResult is AppResult.Failure)
    }

    // 7. Failure to create the next segment (Storage failure)
    @Test
    fun rotation_failureCreatingNextStaging_transitionsToError() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }

        engine.startRecording()

        // Create an un-creatable directory structure or make baseDir invalid
        val badManager = OutputFileManager(File(tempDir, "restricted_dir"))
        val badEngine = ProductionRecordingEngine(
            capturePipeline = fakePipeline,
            outputFileManager = badManager,
            stateMachine = RecordingStateMachine(),
            coroutineScope = CoroutineScope(Dispatchers.Unconfined),
            rotationTimer = testTimer,
            idGenerator = { "sess-bad" },
            timeProvider = { currentTime }
        )

        badEngine.startRecording()
        // Delete directory and create a file with same name so mkdirs fails
        File(tempDir, "restricted_dir").deleteRecursively()
        val blockingFile = File(tempDir, "restricted_dir")
        blockingFile.createNewFile()

        val rotResult = badEngine.rotateSegment()
        assertTrue("Rotation must fail if next staging file cannot be created", rotResult is AppResult.Failure)
        assertTrue(badEngine.state.value is RecordingState.Error)
        badEngine.release()
    }

    // 8. Failure to finalize the outgoing segment
    @Test
    fun rotation_failureFinalizingOutgoing_transitionsToError() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }

        engine.startRecording()
        fakePipeline.stopCaptureResult = AppResult.Failure(AppError.HardwareUnavailable("Muxer close fault"))

        val rotResult = engine.rotateSegment()
        assertTrue("Rotation must fail when stopCapture fails", rotResult is AppResult.Failure)
        assertTrue("Engine must enter Error state", engine.state.value is RecordingState.Error)
        val errorState = engine.state.value as RecordingState.Error
        assertTrue(errorState.error is RecordingError.SegmentFinalizationFailed)
    }

    // 9. Stale callback rejection during and after rotation
    @Test
    fun rotation_staleCallbackFromPreviousSession_ignored() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }

        engine.startRecording()
        engine.rotateSegment()

        // Stale error with mismatched session ID arrives
        fakePipeline.triggerAsyncError("older-stale-session-id", AppError.HardwareUnavailable("Stale error"))

        // Active session should remain unaffected in Recording state
        assertTrue(engine.state.value is RecordingState.Recording)
        assertEquals("sess-rot-1", engine.activeSession?.id)
        assertEquals(1, engine.activeSegment?.sequenceNumber)
    }

    // 10. Invalid or empty output rejection during rotation
    @Test
    fun rotation_emptyOutgoingOutput_rejectedAndQuarantined() = runBlocking {
        // Output file is left 0 bytes
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.createNewFile() // 0 bytes
        }

        engine.startRecording()
        fakePipeline.stopCaptureResult = AppResult.Success(
            CaptureFinalizationResult(
                file = fakePipeline.recordedOutputFile ?: File(""),
                fileSizeBytes = 0L,
                durationMs = 0L,
                isSuccessful = false
            )
        )

        val rotResult = engine.rotateSegment()
        assertTrue("Empty output must fail rotation", rotResult is AppResult.Failure)
        assertTrue(engine.state.value is RecordingState.Error)

        // Verify quarantined file created
        val files = tempDir.listFiles() ?: emptyArray()
        val corrupt = files.filter { it.name.endsWith(OutputFileManager.CORRUPT_SUFFIX) }
        assertTrue("Corrupted marker file must exist", corrupt.isNotEmpty())
    }

    // 11. Observation via finalizedSegments flow
    @Test
    fun rotation_emitsToFinalizedSegmentsFlow() = runBlocking {
        fakePipeline.onStartCaptureHook = {
            fakePipeline.recordedOutputFile?.writeBytes(ByteArray(1024) { 1 })
        }

        engine.startRecording()
        engine.rotateSegment()

        val emittedSegment = engine.finalizedSegments.first()
        assertNotNull(emittedSegment)
        assertEquals(0, emittedSegment.sequenceNumber)
        assertEquals(SegmentStatus.COMPLETED, emittedSegment.status)
    }
}

/**
 * Controllable rotation timer for deterministic unit testing.
 */
class TestRotationTimer : RotationTimer {
    var scheduledDurationMs: Long? = null
    var onRotateCallback: (suspend () -> Unit)? = null
    var cancelled = false

    override fun scheduleRotation(durationMs: Long, onRotate: suspend () -> Unit) {
        scheduledDurationMs = durationMs
        onRotateCallback = onRotate
        cancelled = false
    }

    override fun cancel() {
        cancelled = true
        onRotateCallback = null
    }

    suspend fun fire() {
        onRotateCallback?.invoke()
    }
}
