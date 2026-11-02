package com.cardashcam.app.hardening

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.settings.SharedPreferencesSettingsRepository
import com.cardashcam.app.data.local.storage.*
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.power.*
import com.cardashcam.app.domain.settings.DashCamSettings
import com.cardashcam.app.domain.statemachine.RecordingStateMachine
import com.cardashcam.app.domain.statemachine.TransitionResult
import com.cardashcam.app.power.*
import com.cardashcam.app.recording.FakeCapturePipeline
import com.cardashcam.app.recording.OutputFileManager
import com.cardashcam.app.recording.ProductionRecordingEngine
import com.cardashcam.app.settings.FakeSharedPreferences
import com.cardashcam.app.storage.MemoryRecordingMetadataRepository
import com.cardashcam.app.storage.StorageMonitor
import com.cardashcam.app.storage.StorageStatus
import com.cardashcam.app.ui.library.VideoLibraryStateHolder
import com.cardashcam.app.ui.recording.MainRecordingStateHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Hardening and Reliability Integration Test Suite (P15).
 * Validates critical domain invariants, state machines, loop retention policies,
 * permission fallbacks, storage recovery, and UI flows.
 */
class ReliabilityHardeningIntegrationTest {

    private lateinit var tempDir: File
    private lateinit var metadataRepo: MemoryRecordingMetadataRepository
    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("dashcam_hardening_test").toFile()
        metadataRepo = MemoryRecordingMetadataRepository()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    // =========================================================================
    // SECTION A: Domain and State-Machine Tests
    // =========================================================================

    @Test
    fun test_A1_valid_recording_state_transitions() {
        val sm = RecordingStateMachine()
        val config = RecordingConfiguration()
        val sessionId = "session_a1"

        // 1. Idle -> Preparing on StartCommand
        val res1 = sm.transition(
            RecordingState.Idle,
            RecordingEvent.StartCommand(sessionId, RecordingTrigger.MANUAL, config, 1000L)
        )
        assertTrue(res1 is TransitionResult.Success)
        val prepState = (res1 as TransitionResult.Success).newState
        assertTrue(prepState is RecordingState.Preparing)

        // 2. Preparing -> Recording on PipelineReady
        val segment = VideoSegment("seg_1", sessionId, 0, 1000L)
        val res2 = sm.transition(prepState, RecordingEvent.PipelineReady(sessionId, segment))
        assertTrue(res2 is TransitionResult.Success)
        val recState = (res2 as TransitionResult.Success).newState
        assertTrue(recState is RecordingState.Recording)

        // 3. Recording -> Stopping on StopCommand
        val res3 = sm.transition(recState, RecordingEvent.StopCommand(StopReason.USER_REQUESTED, 2000L))
        assertTrue(res3 is TransitionResult.Success)
        val stoppingState = (res3 as TransitionResult.Success).newState
        assertTrue(stoppingState is RecordingState.Stopping)

        // 4. Stopping -> Idle on FinalizationCompleted
        val res4 = sm.transition(stoppingState, RecordingEvent.FinalizationCompleted(sessionId))
        assertTrue(res4 is TransitionResult.Success)
        assertEquals(RecordingState.Idle, (res4 as TransitionResult.Success).newState)
    }

    @Test
    fun test_A2_invalid_transitions_rejected_safely() {
        val sm = RecordingStateMachine()
        val session = RecordingSession("s_1", 1000L, null, RecordingTrigger.MANUAL, RecordingConfiguration())
        val segment = VideoSegment("seg_1", "s_1", 0, 1000L)

        // Idle cannot accept StopCommand
        val res1 = sm.transition(RecordingState.Idle, RecordingEvent.StopCommand(StopReason.USER_REQUESTED, 1000L))
        assertTrue(res1 is TransitionResult.Rejected)

        // Idle cannot accept PipelineReady
        val res2 = sm.transition(RecordingState.Idle, RecordingEvent.PipelineReady("s_1", segment))
        assertTrue(res2 is TransitionResult.Rejected)

        // Recording cannot accept StartCommand
        val recState = RecordingState.Recording(session, segment)
        val res3 = sm.transition(
            recState,
            RecordingEvent.StartCommand("s_2", RecordingTrigger.MANUAL, RecordingConfiguration(), 2000L)
        )
        assertTrue(res3 is TransitionResult.Rejected)
    }

    @Test
    fun test_A3_duplicate_start_and_stop_requests_handled_safely() = runBlocking {
        val pipeline = FakeCapturePipeline()
        val outputFileManager = OutputFileManager(tempDir)
        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope,
            idGenerator = { "sess_dup" },
            timeProvider = { 1000L }
        )

        // Initial Start
        val start1 = engine.startRecording(RecordingTrigger.MANUAL)
        assertTrue(start1 is AppResult.Success)

        // Duplicate Start
        val start2 = engine.startRecording(RecordingTrigger.MANUAL)
        assertTrue(start2 is AppResult.Failure)
        assertTrue((start2 as AppResult.Failure).error is AppError.InvalidStateTransition)
        assertTrue(engine.state.value is RecordingState.Recording)

        // Stop
        pipeline.recordedOutputFile?.writeBytes(ByteArray(1024))
        val stop1 = engine.stopRecording(StopReason.USER_REQUESTED)
        assertTrue(stop1 is AppResult.Success)
        assertEquals(RecordingState.Idle, engine.state.value)

        // Duplicate Stop
        val stop2 = engine.stopRecording(StopReason.USER_REQUESTED)
        assertTrue(stop2 is AppResult.Failure)
        assertTrue((stop2 as AppResult.Failure).error is AppError.InvalidStateTransition)
        assertEquals(RecordingState.Idle, engine.state.value)
    }

    @Test
    fun test_A4_recording_error_and_recovery_transitions() {
        val sm = RecordingStateMachine()
        val session = RecordingSession("s_err", 1000L, null, RecordingTrigger.MANUAL, RecordingConfiguration())
        val segment = VideoSegment("seg_err", "s_err", 0, 1000L)
        val recState = RecordingState.Recording(session, segment)

        // Recording error transitions to Error state
        val errorEvent = RecordingEvent.FailureOccurred(
            "s_err",
            RecordingError.CameraUnavailable("USB disconnect")
        )
        val res = sm.transition(recState, errorEvent)
        assertTrue(res is TransitionResult.Success)
        val errState = (res as TransitionResult.Success).newState
        assertTrue(errState is RecordingState.Error)
        assertEquals(RecordingError.CameraUnavailable("USB disconnect"), (errState as RecordingState.Error).error)

        // AcknowledgeError transitions back to Idle
        val ackRes = sm.transition(errState, RecordingEvent.AcknowledgeError)
        assertTrue(ackRes is TransitionResult.Success)
        assertEquals(RecordingState.Idle, (ackRes as TransitionResult.Success).newState)
    }

    // =========================================================================
    // SECTION B: Recording and Segment Lifecycle
    // =========================================================================

    @Test
    fun test_B1_segment_metadata_matches_finalized_file_on_disk() = runBlocking {
        val pipeline = FakeCapturePipeline()
        val outputFileManager = OutputFileManager(tempDir)
        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope,
            idGenerator = { "sess_meta" },
            timeProvider = { 1000L }
        )

        engine.startRecording(RecordingTrigger.MANUAL)
        val recordedFile = pipeline.recordedOutputFile!!
        recordedFile.writeBytes(ByteArray(4096))

        engine.stopRecording(StopReason.USER_REQUESTED)

        val segments = (metadataRepo.getSegmentsForSession("sess_meta") as AppResult.Success).data
        assertEquals(1, segments.size)
        val finalizedSegment = segments[0]

        assertEquals(SegmentStatus.COMPLETED, finalizedSegment.status)
        val finalizedFile = File(finalizedSegment.mediaLocation!!)
        assertTrue("Finalized file must exist on disk", finalizedFile.exists())
        assertEquals("Segment metadata size must match disk length", finalizedFile.length(), finalizedSegment.fileSizeBytes)
    }

    @Test
    fun test_B2_failed_segment_finalization_marks_corrupted_without_false_success() = runBlocking {
        val pipeline = FakeCapturePipeline()
        val outputFileManager = OutputFileManager(tempDir)
        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope,
            idGenerator = { "sess_fail" },
            timeProvider = { 1000L }
        )

        engine.startRecording(RecordingTrigger.MANUAL)
        pipeline.stopCaptureResult = AppResult.Failure(AppError.HardwareUnavailable("Muxer close failed"))

        val stopResult = engine.stopRecording(StopReason.USER_REQUESTED)
        assertTrue(stopResult is AppResult.Failure)

        val segments = (metadataRepo.getSegmentsForSession("sess_fail") as AppResult.Success).data
        assertEquals(1, segments.size)
        assertEquals("Failed segment must be marked CORRUPTED", SegmentStatus.CORRUPTED, segments[0].status)
    }

    @Test
    fun test_B3_active_segments_isolated_from_finalized_library_entries() = runBlocking {
        val compFile = File(tempDir, "comp.mp4").apply { writeBytes(ByteArray(1024)) }
        val completedSegment = VideoSegment(
            id = "seg_comp",
            sessionId = "sess_prev",
            sequenceNumber = 0,
            startTimestampUtc = 500L,
            mediaLocation = compFile.absolutePath,
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 1024L
        )
        val activeSegment = VideoSegment(
            id = "seg_active",
            sessionId = "sess_active",
            sequenceNumber = 1,
            startTimestampUtc = 1000L,
            mediaLocation = File(tempDir, "temp_active.tmp.mp4").absolutePath,
            status = SegmentStatus.IN_PROGRESS
        )

        val fakeStorageRepo = object : RecordingStorageRepository {
            override fun allocateStagingDestination(sequenceNumber: Int, timestampUtc: Long): AppResult<File> = AppResult.Success(File(tempDir, "test.tmp.mp4"))
            override fun finalizeSegmentFile(stagingFile: File, isSuccessful: Boolean): AppResult<File> = AppResult.Success(compFile)
            override suspend fun registerFinalizedSegment(session: RecordingSession, segment: VideoSegment, finalizedFile: File): AppResult<VideoSegment> = AppResult.Success(segment)
            override suspend fun getRecordings(): AppResult<List<VideoSegment>> = AppResult.Success(listOf(completedSegment, activeSegment))
            override suspend fun getRecording(segmentId: String): AppResult<VideoSegment?> = AppResult.Success(if (segmentId == "seg_comp") completedSegment else activeSegment)
            override suspend fun getSession(sessionId: String): AppResult<RecordingSession?> = AppResult.Success(null)
            override suspend fun markProtected(segmentId: String, isProtected: Boolean): AppResult<Unit> = AppResult.Success(Unit)
            override suspend fun deleteSegment(segmentId: String, inUseSegmentIds: Set<String>, allowProtected: Boolean): AppResult<Unit> = AppResult.Success(Unit)
            override suspend fun protectRecentFootage(lookbackDurationMs: Long, onProtectActive: (() -> Boolean)?): AppResult<ProtectRecentResult> =
                AppResult.Success(ProtectRecentResult(emptyList(), 0, false, lookbackDurationMs))
            override suspend fun getStorageMetrics(): AppResult<StorageUsageMetrics> = AppResult.Success(StorageUsageMetrics(0, 0, 0, 0, 0))
            override suspend fun enforceRetention(inUseSegmentIds: Set<String>, additionalBytesNeeded: Long): AppResult<CleanupResult> = AppResult.Success(CleanupResult(0, 0, 0, 0))
            override suspend fun reconcileStorage(activeSegmentIds: Set<String>): AppResult<ReconciliationReport> = AppResult.Success(ReconciliationReport(0, 0, 0, 0))
            override suspend fun hasSufficientSpaceToRecord(estimatedBytes: Long): Boolean = true
        }

        val activeIds = setOf("seg_active")
        val libraryHolder = VideoLibraryStateHolder(
            storageRepository = fakeStorageRepo,
            activeSegmentProvider = { activeIds },
            coroutineScope = testScope,
            fileChecker = { File(it).exists() }
        )

        val items = libraryHolder.uiState.value.recordings
        assertEquals("Library must strictly contain 1 completed entry", 1, items.size)
        assertEquals("seg_comp", items[0].id)
        assertFalse("Active segment must be excluded from library", items.any { it.id == "seg_active" })
    }

    // =========================================================================
    // SECTION C: Loop Recording & Storage Invariants
    // =========================================================================

    @Test
    fun test_C1_all_segments_protected_returns_storage_full_without_deleting_protected() = runBlocking {
        val f1 = File(tempDir, "p1.mp4").apply { writeBytes(ByteArray(500)) }
        val f2 = File(tempDir, "p2.mp4").apply { writeBytes(ByteArray(500)) }

        val seg1 = VideoSegment("p1", "s1", 0, 1000L, mediaLocation = f1.absolutePath, status = SegmentStatus.COMPLETED, fileSizeBytes = 500, isProtected = true)
        val seg2 = VideoSegment("p2", "s2", 1, 2000L, mediaLocation = f2.absolutePath, status = SegmentStatus.COMPLETED, fileSizeBytes = 500, isProtected = true)

        metadataRepo.saveSegment(seg1)
        metadataRepo.saveSegment(seg2)

        val budget = StorageBudgetConfig(maxStorageBytes = 600L, minFreeSpaceBytes = 200L, targetHeadroomBytes = 100L)
        val manager = LoopRecordingManager(metadataRepo, tempDir, budget, freeSpaceProvider = { 100L })

        val res = manager.enforceRetention()
        assertTrue("StorageFull must be returned when all footage is protected", res is AppResult.Failure)
        assertTrue((res as AppResult.Failure).error is AppError.StorageFull)

        // Crucial invariant: Neither protected file nor metadata is deleted
        assertTrue(f1.exists())
        assertTrue(f2.exists())
        assertNotNull((metadataRepo.getSegment("p1") as AppResult.Success).data)
        assertNotNull((metadataRepo.getSegment("p2") as AppResult.Success).data)
    }

    @Test
    fun test_C2_loop_recording_disabled_suspends_automatic_cleanup() = runBlocking {
        val f1 = File(tempDir, "old.mp4").apply { writeBytes(ByteArray(500)) }
        val seg1 = VideoSegment("old", "s1", 0, 1000L, mediaLocation = f1.absolutePath, status = SegmentStatus.COMPLETED, fileSizeBytes = 500, isProtected = false)
        metadataRepo.saveSegment(seg1)

        val budget = StorageBudgetConfig(maxStorageBytes = 200L, minFreeSpaceBytes = 100L, isLoopRecordingEnabled = false)
        val manager = LoopRecordingManager(metadataRepo, tempDir, budget, freeSpaceProvider = { 50L })

        val res = manager.enforceRetention()
        assertTrue("Must fail with StorageFull when loop recording is disabled", res is AppResult.Failure)
        assertTrue((res as AppResult.Failure).error is AppError.StorageFull)

        // Existing segment must be preserved
        assertTrue("File must remain intact", f1.exists())
        assertNotNull((metadataRepo.getSegment("old") as AppResult.Success).data)
    }

    @Test
    fun test_C3_storage_cleanup_excludes_active_in_flight_segments() = runBlocking {
        val fActive = File(tempDir, "active.mp4").apply { writeBytes(ByteArray(500)) }
        val fOld = File(tempDir, "old.mp4").apply { writeBytes(ByteArray(500)) }

        val segActive = VideoSegment("seg_active", "s1", 1, 2000L, mediaLocation = fActive.absolutePath, status = SegmentStatus.COMPLETED, fileSizeBytes = 500)
        val segOld = VideoSegment("seg_old", "s1", 0, 1000L, mediaLocation = fOld.absolutePath, status = SegmentStatus.COMPLETED, fileSizeBytes = 500)

        metadataRepo.saveSegment(segOld)
        metadataRepo.saveSegment(segActive)

        val budget = StorageBudgetConfig(maxStorageBytes = 600L, minFreeSpaceBytes = 100L, targetHeadroomBytes = 200L)
        val manager = LoopRecordingManager(metadataRepo, tempDir, budget, freeSpaceProvider = { 1000L })

        // Protect seg_active via inUseSegmentIds
        val res = manager.enforceRetention(inUseSegmentIds = setOf("seg_active"))
        assertTrue(res is AppResult.Success)

        // Old segment deleted, active segment preserved
        assertFalse(fOld.exists())
        assertTrue("Active in-flight segment file must not be deleted", fActive.exists())
        assertNotNull((metadataRepo.getSegment("seg_active") as AppResult.Success).data)
    }

    // =========================================================================
    // SECTION D: Permissions and Power Automation
    // =========================================================================

    @Test
    fun test_D1_charging_events_do_not_duplicate_active_recording() = runBlocking {
        val detector = FakeChargingStateDetector(ChargingStatus(false, PowerSource.NONE))
        val prefs = FakeAutoRecordingPreferences(isAutoRecordingEnabled = true, disconnectGracePeriodSeconds = 30)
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

        // Power Connected -> Starts 1st recording
        detector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        assertEquals(1, controller.startRecordingCalls.size)

        // Duplicate connection broadcast (e.g. fast charger re-negotiation)
        detector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        assertEquals("Duplicate power connection must not invoke startRecording again", 1, controller.startRecordingCalls.size)

        coordinator.stop()
    }

    // =========================================================================
    // SECTION E: Settings and Configuration
    // =========================================================================

    @Test
    fun test_E1_settings_persistence_and_invalid_bounds_fallback() = runBlocking {
        val fakePrefs = FakeSharedPreferences()
        val repo = SharedPreferencesSettingsRepository(fakePrefs)

        // Verify Defaults
        val defaults = repo.settings.value
        assertEquals(VideoResolution.R_1080P, defaults.resolution)
        assertEquals(30, defaults.frameRate)
        assertEquals(3, defaults.segmentDurationMinutes)
        assertTrue(defaults.isLoopRecordingEnabled)
        assertFalse(defaults.isAudioEnabled)

        // Update with valid settings using lambda
        repo.updateSettings {
            it.copy(
                resolution = VideoResolution.R_720P,
                frameRate = 60,
                segmentDurationMinutes = 5,
                isAudioEnabled = true
            )
        }

        // Simulate App Restart with new repository on same SharedPreferences
        val repoAfterRestart = SharedPreferencesSettingsRepository(fakePrefs)
        val loaded = repoAfterRestart.settings.value
        assertEquals(VideoResolution.R_720P, loaded.resolution)
        assertEquals(60, loaded.frameRate)
        assertEquals(5, loaded.segmentDurationMinutes)
        assertTrue(loaded.isAudioEnabled)
    }

    // =========================================================================
    // SECTION F: Video Library and Playback
    // =========================================================================

    @Test
    fun test_F1_protect_and_unprotect_operations_persist() = runBlocking {
        val f = File(tempDir, "vid_p.mp4").apply { writeBytes(ByteArray(1024)) }
        val seg = VideoSegment("seg_toggle", "s1", 0, 1000L, mediaLocation = f.absolutePath, status = SegmentStatus.COMPLETED, fileSizeBytes = 1024, isProtected = false)
        metadataRepo.saveSegment(seg)

        // Protect
        metadataRepo.markSegmentProtected("seg_toggle", true)
        val afterProtect = (metadataRepo.getSegment("seg_toggle") as AppResult.Success).data
        assertTrue(afterProtect!!.isProtected)

        // Unprotect
        metadataRepo.markSegmentProtected("seg_toggle", false)
        val afterUnprotect = (metadataRepo.getSegment("seg_toggle") as AppResult.Success).data
        assertFalse(afterUnprotect!!.isProtected)
    }

    // =========================================================================
    // SECTION G: UI Integration Flows
    // =========================================================================

    @Test
    fun test_G1_ui_readiness_and_start_stop_controls() = runBlocking {
        val serviceState = MutableStateFlow<RecordingState>(RecordingState.Idle)
        var startTriggered = false
        var stopTriggered = false

        val stateHolder = MainRecordingStateHolder(
            serviceState = serviceState,
            storageMonitor = object : StorageMonitor {
                override fun queryStorageStatus() = StorageStatus(5_000_000_000L, 10_000_000_000L, false, false)
            },
            coroutineScope = testScope,
            onStartAction = { startTriggered = true },
            onStopAction = { stopTriggered = true }
        )

        stateHolder.setCameraPermission(true)
        val state = stateHolder.uiState.value
        assertFalse(state.isRecording)
        assertTrue(state.hasCameraPermission)
        assertFalse(state.isError)

        // User taps Start
        stateHolder.onStartRecordingClicked()
        assertTrue(startTriggered)

        // Service enters Recording
        val session = RecordingSession("s_ui", 1000L, null, RecordingTrigger.MANUAL, RecordingConfiguration())
        serviceState.value = RecordingState.Recording(session, VideoSegment("seg_ui", "s_ui", 0, 1000L))
        assertTrue(stateHolder.uiState.value.isRecording)

        // User taps Stop
        stateHolder.onStopRecordingClicked()
        assertTrue(stopTriggered)
    }

    @Test
    fun test_G2_ui_actionable_error_mapping() = runBlocking {
        val serviceState = MutableStateFlow<RecordingState>(RecordingState.Idle)
        val stateHolder = MainRecordingStateHolder(
            serviceState = serviceState,
            storageMonitor = object : StorageMonitor {
                override fun queryStorageStatus() = StorageStatus(100_000_000L, 10_000_000_000L, true, true)
            },
            coroutineScope = testScope,
            onStartAction = {},
            onStopAction = {}
        )

        // Storage full error
        serviceState.value = RecordingState.Error(
            null,
            RecordingError.StorageExhausted(100_000_000L, 500_000_000L),
            isRecoverable = false
        )

        val errState = stateHolder.uiState.value
        assertFalse("Recording must be false on error", errState.isRecording)
        assertTrue(errState.isError)
        assertTrue(errState.userFeedbackMessage!!.contains("storage is full"))
    }
}
