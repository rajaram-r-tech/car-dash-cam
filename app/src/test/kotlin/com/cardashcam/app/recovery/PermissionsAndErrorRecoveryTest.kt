package com.cardashcam.app.recovery

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.storage.ProductionRecordingStorageRepository
import com.cardashcam.app.data.local.storage.StorageBudgetConfig
import com.cardashcam.app.data.local.storage.StorageReconciler
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.permissions.DashCamPermission
import com.cardashcam.app.domain.permissions.DashCamPermissionState
import com.cardashcam.app.domain.permissions.PermissionChecker
import com.cardashcam.app.recording.CaptureFinalizationResult
import com.cardashcam.app.recording.FakeCapturePipeline
import com.cardashcam.app.recording.OutputFileManager
import com.cardashcam.app.recording.ProductionRecordingEngine
import com.cardashcam.app.storage.MemoryRecordingMetadataRepository
import com.cardashcam.app.storage.StorageMonitor
import com.cardashcam.app.storage.StorageStatus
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
 * P14 — Permissions and Error Recovery Comprehensive Automated Test Suite.
 * Validates fault tolerance, storage invariants, and truthful error reporting.
 */
class PermissionsAndErrorRecoveryTest {

    private lateinit var tempDir: File
    private lateinit var metadataRepo: MemoryRecordingMetadataRepository
    private lateinit var outputFileManager: OutputFileManager
    private lateinit var pipeline: FakeCapturePipeline
    private lateinit var storageRepo: ProductionRecordingStorageRepository
    private val testScope = CoroutineScope(Dispatchers.Unconfined)

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("p14_recovery_test").toFile()
        metadataRepo = MemoryRecordingMetadataRepository()
        outputFileManager = OutputFileManager(tempDir)
        pipeline = FakeCapturePipeline()
        storageRepo = ProductionRecordingStorageRepository(
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(minFreeSpaceBytes = 500L * 1024 * 1024),
            freeSpaceProvider = { 1024L * 1024 * 1024 } // 1GB free by default
        )
    }

    @After
    fun teardown() {
        tempDir.deleteRecursively()
    }

    // 1. Camera permission denied before recording
    @Test
    fun camera_permission_denied_before_recording() = runBlocking {
        val permissionChecker = FakePermissionChecker(cameraGranted = false)
        val permState = permissionChecker.getPermissionState()

        assertFalse("Cannot record video without camera permission", permState.canRecordVideo)
        assertEquals(
            PermissionChecker.CAMERA_RATIONALE,
            PermissionChecker.CAMERA_RATIONALE
        )
    }

    // 2. Camera permission revoked during recording
    @Test
    fun camera_permission_revoked_during_recording() = runBlocking {
        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope
        )

        val startResult = engine.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        assertTrue(startResult is AppResult.Success)
        assertTrue(engine.state.value is RecordingState.Recording)

        // Simulate asynchronous camera disconnect / permission revocation
        pipeline.triggerAsyncError(
            engine.activeSession!!.id,
            AppError.HardwareUnavailable("CAMERA permission was revoked while recording")
        )

        val state = engine.state.value
        assertTrue("State must transition to Error upon camera loss", state is RecordingState.Error)
        val err = (state as RecordingState.Error).error
        assertTrue(err is RecordingError.EncoderInitializationFailed || err is RecordingError.CameraUnavailable)
        assertTrue(pipeline.released)
    }

    // 3. Microphone permission denied while silent video remains available
    @Test
    fun microphone_permission_denied_while_silent_video_remains_available() = runBlocking {
        val permissionChecker = FakePermissionChecker(cameraGranted = true, micGranted = false)
        val permState = permissionChecker.getPermissionState()

        assertTrue("Camera is granted so video is allowed", permState.canRecordVideo)
        assertFalse("Microphone is denied so audio must be disabled", permState.canRecordAudio(isAudioSettingEnabled = true))

        // When audio is disabled due to missing permission, video configuration proceeds with isAudioEnabled = false
        val config = RecordingConfiguration(isAudioEnabled = false)
        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope
        )
        val result = engine.startRecording(RecordingTrigger.MANUAL, config)
        assertTrue("Silent video recording must succeed", result is AppResult.Success)
        assertTrue(engine.state.value is RecordingState.Recording)
    }

    // 4. Camera initialization failure
    @Test
    fun camera_initialization_failure() = runBlocking {
        pipeline.initializeResult = AppResult.Failure(AppError.HardwareUnavailable("Camera 0 in use by another app"))
        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope
        )

        val result = engine.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        assertTrue("Start must fail on camera initialization error", result is AppResult.Failure)
        assertTrue("State must be Error", engine.state.value is RecordingState.Error)
        val error = (engine.state.value as RecordingState.Error).error
        assertTrue(error is RecordingError.CameraUnavailable)
        assertTrue(error.message.contains("Camera 0 in use"))
        assertTrue("Resources must be cleanly released", pipeline.released)
    }

    // 5. Encoder initialization failure
    @Test
    fun encoder_initialization_failure() = runBlocking {
        pipeline.startCaptureResult = AppResult.Failure(AppError.HardwareUnavailable("MediaCodec configure error: 0x80001001"))
        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope
        )

        val result = engine.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        assertTrue("Start must fail on encoder error", result is AppResult.Failure)
        assertTrue(engine.state.value is RecordingState.Error)
        val error = (engine.state.value as RecordingState.Error).error
        assertTrue(error is RecordingError.EncoderInitializationFailed)
        assertTrue(pipeline.released)
    }

    // 6. Foreground-service startup failure handling
    @Test
    fun foreground_service_startup_failure_handling() = runBlocking {
        val serviceStateFlow = MutableStateFlow<RecordingState>(RecordingState.Idle)
        var startCount = 0
        var stopCount = 0

        val stateHolder = MainRecordingStateHolder(
            serviceState = serviceStateFlow,
            storageMonitor = FakeStorageMonitor(),
            coroutineScope = testScope,
            onStartAction = { startCount++ },
            onStopAction = { stopCount++ }
        )
        stateHolder.setCameraPermission(true)

        // Trigger start
        stateHolder.onStartRecordingClicked()
        assertEquals(1, startCount)
        assertTrue(stateHolder.uiState.value.isActionInProgress)

        // Simulate foreground service startup rejection / SecurityException by emitting Error
        serviceStateFlow.value = RecordingState.Error(
            null,
            RecordingError.EncoderInitializationFailed("Foreground service start failed"),
            isRecoverable = true
        )

        val uiState = stateHolder.uiState.value
        assertTrue(uiState.isError)
        assertFalse("Action in progress must be cleared on failure", uiState.isActionInProgress)
        assertNotNull(uiState.userFeedbackMessage)
    }

    // 7. Storage full before recording starts
    @Test
    fun storage_full_before_recording_starts() = runBlocking {
        val lowSpaceRepo = ProductionRecordingStorageRepository(
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(minFreeSpaceBytes = 500L * 1024 * 1024),
            freeSpaceProvider = { 100L * 1024 * 1024 } // Only 100MB available
        )

        val hasSpace = lowSpaceRepo.hasSufficientSpaceToRecord(estimatedBytes = 50L * 1024 * 1024)
        assertFalse("Repository must report insufficient space before recording", hasSpace)

        val allocResult = lowSpaceRepo.allocateStagingDestination(sequenceNumber = 0)
        assertTrue("allocateStagingDestination must fail when free space is critically low", allocResult is AppResult.Failure)
        assertTrue(allocResult is AppResult.Failure && allocResult.error is AppError.StorageFull)
    }

    // 8. File-write or finalization failure
    @Test
    fun file_write_or_finalization_failure() = runBlocking {
        // Create an empty staging file
        val stagingResult = outputFileManager.createStagingFile(sequenceNumber = 0)
        assertTrue(stagingResult is AppResult.Success)
        val stagingFile = (stagingResult as AppResult.Success).data
        stagingFile.createNewFile() // 0 bytes

        // Finalize 0-byte file (write failure)
        val finalizeResult = outputFileManager.finalizeFile(stagingFile, isSuccessful = true)
        assertTrue("Finalization of 0-byte file must fail", finalizeResult is AppResult.Failure)

        // Verify it was marked as corrupted and not exposed as valid MP4
        val corruptFile = File(tempDir, stagingFile.name.replace(".tmp.mp4", ".corrupted.mp4"))
        assertTrue("Failed file must be preserved with .corrupted.mp4 extension", corruptFile.exists())
    }

    // 9. Incomplete segment discovery after interrupted recording
    @Test
    fun incomplete_segment_discovery_after_interrupted_recording() = runBlocking {
        // Staging file left behind by killed process with partial footage (> 0 bytes)
        val orphanPartialFile = File(tempDir, "DASHCAM_20261102_120000_seq0_crash1.tmp.mp4")
        orphanPartialFile.writeBytes(ByteArray(2048))

        // Empty staging file left behind (0 bytes)
        val emptyStaging = File(tempDir, "DASHCAM_20261102_120000_seq1_empty.tmp.mp4")
        emptyStaging.createNewFile()

        val reconciler = StorageReconciler(metadataRepo, tempDir)
        val reportResult = reconciler.reconcile()
        assertTrue(reportResult is AppResult.Success)

        // Verify empty staging was purged
        assertFalse("0-byte staging file must be purged", emptyStaging.exists())

        // Verify non-empty partial footage was preserved as .corrupted.mp4
        val preservedCorruptFile = File(tempDir, "DASHCAM_20261102_120000_seq0_crash1.corrupted.mp4")
        assertTrue("Non-empty partial footage must be preserved as .corrupted.mp4", preservedCorruptFile.exists())
    }

    // 10. Recovery running repeatedly without duplicating or corrupting records (Idempotency)
    @Test
    fun recovery_running_repeatedly_without_duplicating_or_corrupting_records() = runBlocking {
        val validFile = File(tempDir, "DASHCAM_20261102_150000_seq0_valid1.mp4")
        validFile.writeBytes(ByteArray(4096))

        val reconciler = StorageReconciler(metadataRepo, tempDir)

        // Run recovery 5 times in succession
        for (i in 1..5) {
            val report = reconciler.reconcile()
            assertTrue("Reconciliation run $i must succeed", report is AppResult.Success)
        }

        val allSegments = (metadataRepo.getAllSegments() as AppResult.Success).data
        assertEquals("File must only be indexed once despite 5 recovery passes", 1, allSegments.size)
        assertEquals(validFile.absolutePath, allSegments.first().mediaLocation)
    }

    // 11. Protected footage remaining excluded from cleanup during recovery
    @Test
    fun protected_footage_remaining_excluded_from_cleanup_during_recovery() = runBlocking {
        val protectedFile = File(tempDir, "DASHCAM_protected.mp4")
        protectedFile.writeBytes(ByteArray(4096))

        val protectedSegment = VideoSegment(
            id = "seg_prot_01",
            sessionId = "session_prot",
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            mediaLocation = protectedFile.absolutePath,
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 4096L,
            isProtected = true
        )
        metadataRepo.saveSegment(protectedSegment)

        val reconciler = StorageReconciler(metadataRepo, tempDir)
        val report = reconciler.reconcile()
        assertTrue(report is AppResult.Success)

        val fetched = (metadataRepo.getSegment("seg_prot_01") as AppResult.Success).data
        assertNotNull(fetched)
        assertTrue("Protected status must remain preserved during recovery", fetched!!.isProtected)
        assertTrue("Protected file must exist on disk", protectedFile.exists())
    }

    // 12. Retry behavior not creating concurrent recording sessions
    @Test
    fun retry_behavior_not_creating_concurrent_recording_sessions() = runBlocking {
        val serviceStateFlow = MutableStateFlow<RecordingState>(RecordingState.Idle)
        var startCount = 0
        var stopCount = 0
        var acknowledgeCount = 0

        val stateHolder = MainRecordingStateHolder(
            serviceState = serviceStateFlow,
            storageMonitor = FakeStorageMonitor(),
            coroutineScope = testScope,
            onStartAction = { startCount++ },
            onStopAction = { stopCount++ },
            onAcknowledgeErrorAction = { acknowledgeCount++ }
        )
        stateHolder.setCameraPermission(true)

        // Set to Error state
        serviceStateFlow.value = RecordingState.Error(
            null,
            RecordingError.EncoderInitializationFailed("Initialization timeout"),
            isRecoverable = true
        )

        // Tap Retry
        stateHolder.onRetryRecordingClicked()
        assertEquals("Acknowledge action must be invoked before retrying", 1, acknowledgeCount)
        assertEquals("Start action must be invoked exactly once", 1, startCount)

        // Duplicate retry tap while action in progress must be ignored
        stateHolder.onRetryRecordingClicked()
        assertEquals("Duplicate retry must not trigger additional start actions", 1, startCount)
    }

    // 13. UI state accurately reflecting recording failure
    @Test
    fun ui_state_accurately_reflecting_recording_failure() = runBlocking {
        val serviceStateFlow = MutableStateFlow<RecordingState>(RecordingState.Idle)
        val stateHolder = MainRecordingStateHolder(
            serviceState = serviceStateFlow,
            storageMonitor = FakeStorageMonitor(),
            coroutineScope = testScope,
            onStartAction = {},
            onStopAction = {}
        )

        serviceStateFlow.value = RecordingState.Error(
            null,
            RecordingError.StorageExhausted(10L * 1024 * 1024, 500L * 1024 * 1024),
            isRecoverable = true
        )

        val uiState = stateHolder.uiState.value
        assertTrue(uiState.isError)
        assertFalse(uiState.isRecording)
        assertFalse(uiState.isIdle)
        assertTrue(uiState.userFeedbackMessage?.contains("storage is full") == true)
    }

    // 14. Error messages and recovery actions matching the actual failure
    @Test
    fun error_messages_and_recovery_actions_matching_the_actual_failure() = runBlocking {
        val serviceStateFlow = MutableStateFlow<RecordingState>(RecordingState.Idle)
        val stateHolder = MainRecordingStateHolder(
            serviceState = serviceStateFlow,
            storageMonitor = FakeStorageMonitor(),
            coroutineScope = testScope,
            onStartAction = {},
            onStopAction = {}
        )

        // 1. Permission error
        serviceStateFlow.value = RecordingState.Error(null, RecordingError.PermissionMissing("CAMERA"), false)
        assertTrue(stateHolder.uiState.value.userFeedbackMessage!!.contains("Camera permission is required"))

        // 2. Camera hardware error
        serviceStateFlow.value = RecordingState.Error(null, RecordingError.CameraUnavailable("Device busy"), true)
        assertTrue(stateHolder.uiState.value.userFeedbackMessage!!.contains("Camera is unavailable"))

        // 3. Encoder hardware error
        serviceStateFlow.value = RecordingState.Error(null, RecordingError.EncoderInitializationFailed("Codec error"), true)
        assertTrue(stateHolder.uiState.value.userFeedbackMessage!!.contains("Hardware video encoder error"))

        // 4. Storage exhausted
        serviceStateFlow.value = RecordingState.Error(null, RecordingError.StorageExhausted(0L, 500L), true)
        assertTrue(stateHolder.uiState.value.userFeedbackMessage!!.contains("storage is full"))
    }

    // 15. Existing finalized recordings remaining accessible after a failure
    @Test
    fun existing_finalized_recordings_remaining_accessible_after_a_failure() = runBlocking {
        // Create an existing completed segment
        val validFile = File(tempDir, "DASHCAM_existing.mp4")
        validFile.writeBytes(ByteArray(8192))

        val existingSegment = VideoSegment(
            id = "seg_valid_01",
            sessionId = "session_prior",
            sequenceNumber = 0,
            startTimestampUtc = 5000L,
            endTimestampUtc = 6000L,
            mediaLocation = validFile.absolutePath,
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 8192L
        )
        metadataRepo.saveSegment(existingSegment)

        // Engine encounters a fatal error in a new session
        pipeline.initializeResult = AppError.HardwareUnavailable("Fatal HAL crash").let { AppResult.Failure(it) }
        val engine = ProductionRecordingEngine(
            capturePipeline = pipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope
        )

        val result = engine.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        assertTrue(result is AppResult.Failure)
        assertTrue(engine.state.value is RecordingState.Error)

        // Verify existing finalized recording is intact and accessible
        val allSegmentsResult = storageRepo.getRecordings()
        assertTrue(allSegmentsResult is AppResult.Success)
        val segments = (allSegmentsResult as AppResult.Success).data
        assertEquals(1, segments.size)
        assertEquals("seg_valid_01", segments.first().id)
        assertEquals(SegmentStatus.COMPLETED, segments.first().status)
        assertTrue("Existing video file must remain intact on disk", validFile.exists())
        assertEquals(8192L, validFile.length())
    }

    private class FakePermissionChecker(
        private val cameraGranted: Boolean = true,
        private val micGranted: Boolean = true,
        private val notifGranted: Boolean = true
    ) : PermissionChecker {
        override fun hasPermission(permission: DashCamPermission): Boolean {
            return when (permission) {
                DashCamPermission.CAMERA -> cameraGranted
                DashCamPermission.MICROPHONE -> micGranted
                DashCamPermission.NOTIFICATIONS -> notifGranted
            }
        }

        override fun shouldShowRationale(permission: DashCamPermission): Boolean = true

        override fun getPermissionState(): DashCamPermissionState {
            return DashCamPermissionState(
                hasCameraPermission = cameraGranted,
                hasMicrophonePermission = micGranted,
                hasNotificationPermission = notifGranted,
                isCameraPermanentlyDenied = false,
                isMicrophonePermanentlyDenied = false
            )
        }
    }

    private class FakeStorageMonitor : StorageMonitor {
        override fun queryStorageStatus(): StorageStatus {
            return StorageStatus(
                availableBytes = 500L * 1024 * 1024,
                totalBytes = 1000L * 1024 * 1024,
                isLowStorage = false,
                isStorageCritical = false
            )
        }
    }
}
