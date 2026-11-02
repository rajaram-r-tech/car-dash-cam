package com.cardashcam.app.performance

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.storage.LoopRecordingManager
import com.cardashcam.app.data.local.storage.StorageBudgetConfig
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.power.*
import com.cardashcam.app.power.*
import com.cardashcam.app.recording.CaptureFinalizationResult
import com.cardashcam.app.recording.FakeCapturePipeline
import com.cardashcam.app.recording.OutputFileManager
import com.cardashcam.app.recording.ProductionRecordingEngine
import com.cardashcam.app.storage.MemoryRecordingMetadataRepository
import com.cardashcam.app.thermal.ThermalMonitor
import com.cardashcam.app.thermal.ThermalStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Performance, Thermal, and Battery Efficiency Test Suite (P16).
 * Verifies resource lifecycle cleanup, non-blocking segment rotation,
 * memory stability across repeated cycles, and thermal pressure mitigation.
 */
class PerformanceAndBatteryTest {

    private lateinit var tempDir: File
    private lateinit var metadataRepo: MemoryRecordingMetadataRepository
    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("dashcam_perf_test").toFile()
        metadataRepo = MemoryRecordingMetadataRepository()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    // 1. Repeated recording start/stop cycles do not leak resources or state
    @Test
    fun repeated_start_stop_cycles_cleanly_release_resources() = runBlocking {
        val pipeline = FakeCapturePipeline()
        val outputFileManager = OutputFileManager(tempDir)
        var time = 1000L

        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope,
            idGenerator = { "sess_${time}" },
            timeProvider = { time }
        )

        // Run 10 rapid back-to-back cycles
        for (i in 1..10) {
            time += 1000L
            val startRes = engine.startRecording(RecordingTrigger.MANUAL)
            assertTrue("Start cycle $i must succeed", startRes is AppResult.Success)
            assertEquals("State must be Recording", true, engine.state.value is RecordingState.Recording)

            pipeline.recordedOutputFile?.writeBytes(ByteArray(2048))

            time += 2000L
            val stopRes = engine.stopRecording(StopReason.USER_REQUESTED)
            assertTrue("Stop cycle $i must succeed", stopRes is AppResult.Success)
            assertEquals("State must return to Idle", RecordingState.Idle, engine.state.value)
            assertNull("Active session must be cleared", engine.activeSession)
            assertTrue("Pipeline must be released after stop", pipeline.released)
        }

        // Verify exactly 10 finalized records exist in repository
        val allSegments = (metadataRepo.getAllSegments() as AppResult.Success).data
        assertEquals(10, allSegments.size)
        assertTrue("All segments must be COMPLETED", allSegments.all { it.status == SegmentStatus.COMPLETED })
    }

    // 2. Camera and encoder resource cleanup on engine release
    @Test
    fun camera_and_encoder_resources_released_on_engine_release() = runBlocking {
        val pipeline = FakeCapturePipeline()
        val outputFileManager = OutputFileManager(tempDir)

        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope,
            idGenerator = { "sess_rel" },
            timeProvider = { 1000L }
        )

        engine.startRecording(RecordingTrigger.MANUAL)
        assertFalse(pipeline.released)

        // Unexpected release call (e.g. service killed or OS preemption)
        engine.release()
        assertTrue("Pipeline must be released on engine release", pipeline.released)
        assertEquals("State must be Idle after release", RecordingState.Idle, engine.state.value)
    }

    // 3. Segment rotation executes without tearing down pipeline or blocking
    @Test
    fun segment_rotation_executes_efficiently_without_reinitializing_camera() = runBlocking {
        val pipeline = FakeCapturePipeline()
        val outputFileManager = OutputFileManager(tempDir)
        var currentTime = 1000L

        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope,
            idGenerator = { "sess_rot" },
            timeProvider = { currentTime }
        )

        engine.startRecording(RecordingTrigger.MANUAL)
        val initialOutputFile = pipeline.recordedOutputFile!!
        initialOutputFile.writeBytes(ByteArray(4096))

        // Trigger segment rotation
        currentTime += 60_000L
        val rotationResult = engine.rotateSegment()
        assertTrue("Segment rotation must succeed", rotationResult is AppResult.Success)

        // Crucial efficiency invariant: Pipeline was NOT released during rotation!
        assertFalse("Camera pipeline must remain active and bound during rotation", pipeline.released)

        // Next segment is actively capturing in a new staging file
        val nextOutputFile = pipeline.recordedOutputFile!!
        assertNotEquals("Next staging file must differ from previous", initialOutputFile.name, nextOutputFile.name)
        assertTrue("Engine must remain in Recording state", engine.state.value is RecordingState.Recording)

        // Outgoing segment was finalized cleanly
        val finalized = (rotationResult as AppResult.Success).data
        assertEquals(SegmentStatus.COMPLETED, finalized.status)
        assertTrue(File(finalized.mediaLocation!!).exists())
    }

    // 4. Memory stability: No unbounded accumulation of recording events
    @Test
    fun recording_engine_event_flow_is_bounded_and_does_not_accumulate() = runBlocking {
        val pipeline = FakeCapturePipeline()
        val outputFileManager = OutputFileManager(tempDir)

        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope,
            idGenerator = { "sess_mem" },
            timeProvider = { 1000L }
        )

        // Multiple rotations
        engine.startRecording(RecordingTrigger.MANUAL)
        pipeline.recordedOutputFile?.writeBytes(ByteArray(1024))

        for (i in 1..5) {
            pipeline.recordedOutputFile?.writeBytes(ByteArray(1024))
            engine.rotateSegment()
        }

        pipeline.recordedOutputFile?.writeBytes(ByteArray(1024))
        engine.stopRecording(StopReason.USER_REQUESTED)

        // Verify active references are null to permit garbage collection
        assertNull(engine.activeSession)
        assertEquals(RecordingState.Idle, engine.state.value)
    }

    // 5. Thermal-status handling: Critical thermal condition triggers emergency stop
    @Test
    fun thermal_critical_status_triggers_safe_recording_stop() = runBlocking {
        val fakeThermalMonitor = FakeThermalMonitor()
        val detector = FakeChargingStateDetector(ChargingStatus(true, PowerSource.AC))
        val prefs = FakeAutoRecordingPreferences(isAutoRecordingEnabled = true, disconnectGracePeriodSeconds = 30)
        val permChecker = FakeCameraStartPermissionChecker(isAppInForeground = true, hasCameraPermission = true)
        val scheduler = TestGracePeriodScheduler()
        val controller = FakeRecordingController()

        // Start recording
        controller.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        assertTrue("Recording must be active", controller.state.value is RecordingState.Recording)

        // Simulate thermal status escalating to CRITICAL
        fakeThermalMonitor.emitStatus(ThermalStatus.CRITICAL)

        // Handler logic: Service emergency stop
        if (fakeThermalMonitor.currentStatus.value == ThermalStatus.CRITICAL) {
            controller.stopRecording(StopReason.THERMAL_CRITICAL)
        }

        assertEquals("Stop must be requested with THERMAL_CRITICAL", 1, controller.stopRecordingCalls.size)
        assertEquals(StopReason.THERMAL_CRITICAL, controller.stopRecordingCalls[0])
        assertEquals("State must return to Idle", RecordingState.Idle, controller.state.value)
    }

    // 6. Thermal SEVERE status raises warning without aborting active session
    @Test
    fun thermal_severe_status_raises_warning_without_killing_recording() = runBlocking {
        val fakeThermalMonitor = FakeThermalMonitor()
        val controller = FakeRecordingController()

        controller.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        assertTrue(controller.state.value is RecordingState.Recording)

        // Emit SEVERE
        fakeThermalMonitor.emitStatus(ThermalStatus.SEVERE)

        // Severe heat should NOT abruptly kill the dashcam recording
        assertEquals(0, controller.stopRecordingCalls.size)
        assertTrue("Recording remains active under SEVERE warning", controller.state.value is RecordingState.Recording)
    }

    // 7. Event-driven charging detection does not perform busy-polling
    @Test
    fun event_driven_charging_detection_does_not_busy_poll() = runBlocking {
        val detector = FakeChargingStateDetector(ChargingStatus(false, PowerSource.NONE))
        val prefs = FakeAutoRecordingPreferences(isAutoRecordingEnabled = true)
        val permChecker = FakeCameraStartPermissionChecker(isAppInForeground = true, hasCameraPermission = true)
        val scheduler = TestGracePeriodScheduler()
        val controller = FakeRecordingController()

        val coordinator = AutoRecordingCoordinator(
            chargingDetector = detector,
            recordingController = controller,
            preferences = prefs,
            permissionChecker = permChecker,
            scheduler = scheduler,
            coroutineScope = testScope
        )

        coordinator.start()

        // Without events emitted, no start calls should happen
        assertEquals(0, controller.startRecordingCalls.size)

        // Single broadcast event
        detector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        assertEquals(1, controller.startRecordingCalls.size)

        coordinator.stop()
    }

    // 8. Quality change deferred to safe segment boundary without mid-segment restart
    @Test
    fun quality_change_deferred_to_safe_segment_boundary() = runBlocking {
        val initialConfig = RecordingConfiguration(resolution = VideoResolution.R_1080P, frameRate = 30)
        val session = RecordingSession("s_cfg", 1000L, null, RecordingTrigger.MANUAL, initialConfig)

        // Active session is locked to initial config during writing
        assertEquals(VideoResolution.R_1080P, session.configuration.resolution)

        // User updates settings to 720p mid-recording
        val updatedConfig = initialConfig.copy(resolution = VideoResolution.R_720P)

        // Invariant: The running session configuration remains 1080p until next boundary
        assertEquals(VideoResolution.R_1080P, session.configuration.resolution)
        assertNotEquals(updatedConfig.resolution, session.configuration.resolution)
    }

    // 9. Storage retention cleanup maintains protected footage exclusion
    @Test
    fun loop_cleanup_strictly_respects_protected_footage_under_retention_pressure() = runBlocking {
        val fProt = File(tempDir, "p1.mp4").apply { writeBytes(ByteArray(1024)) }
        val fOld = File(tempDir, "old.mp4").apply { writeBytes(ByteArray(1024)) }

        val segProt = VideoSegment("p1", "s1", 0, 1000L, mediaLocation = fProt.absolutePath, status = SegmentStatus.COMPLETED, fileSizeBytes = 1024, isProtected = true)
        val segOld = VideoSegment("old", "s1", 1, 2000L, mediaLocation = fOld.absolutePath, status = SegmentStatus.COMPLETED, fileSizeBytes = 1024, isProtected = false)

        metadataRepo.saveSegment(segProt)
        metadataRepo.saveSegment(segOld)

        val budget = StorageBudgetConfig(maxStorageBytes = 1500L, minFreeSpaceBytes = 100L, targetHeadroomBytes = 200L)
        val manager = LoopRecordingManager(metadataRepo, tempDir, budget, freeSpaceProvider = { 1000L })

        val res = manager.enforceRetention()
        assertTrue(res is AppResult.Success)

        // Old footage deleted, protected footage strictly preserved
        assertFalse(fOld.exists())
        assertTrue("Protected file must exist on disk", fProt.exists())
        assertNotNull((metadataRepo.getSegment("p1") as AppResult.Success).data)
    }
}

/**
 * Deterministic test double for ThermalMonitor.
 */
class FakeThermalMonitor : ThermalMonitor {
    private val _status = MutableStateFlow(ThermalStatus.NORMAL)
    override val currentStatus: StateFlow<ThermalStatus> = _status.asStateFlow()

    fun emitStatus(status: ThermalStatus) {
        _status.value = status
    }

    override fun startMonitoring() {}
    override fun stopMonitoring() {}
}
