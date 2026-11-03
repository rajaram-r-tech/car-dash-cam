package com.cardashcam.app.settings

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.settings.SharedPreferencesSettingsRepository
import com.cardashcam.app.data.local.storage.LoopRecordingManager
import com.cardashcam.app.data.local.storage.ProductionRecordingStorageRepository
import com.cardashcam.app.data.local.storage.StorageBudgetConfig
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.domain.power.*
import com.cardashcam.app.domain.settings.DashCamSettings
import com.cardashcam.app.power.*
import com.cardashcam.app.recording.FakeCapturePipeline
import com.cardashcam.app.recording.OutputFileManager
import com.cardashcam.app.recording.ProductionRecordingEngine
import com.cardashcam.app.storage.MemoryRecordingMetadataRepository
import com.cardashcam.app.ui.settings.SettingsStateHolder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SettingsAndConfigurationTest {

    private lateinit var tempDir: File
    private lateinit var fakePrefs: FakeSharedPreferences
    private lateinit var repository: SharedPreferencesSettingsRepository
    private val testScope = CoroutineScope(Dispatchers.Default)

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("settings_test").toFile()
        fakePrefs = FakeSharedPreferences()
        repository = SharedPreferencesSettingsRepository(fakePrefs, Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        tempDir.deleteRecursively()
    }

    // 1. Default settings match project established defaults
    @Test
    fun `test 1 - default settings match project established defaults`() = runBlocking {
        val settings = repository.getSettings()

        assertEquals(VideoResolution.R_1080P, settings.resolution)
        assertEquals(30, settings.frameRate)
        assertEquals(3, settings.segmentDurationMinutes)
        assertTrue(settings.isAudioEnabled)
        assertTrue(settings.isLoopRecordingEnabled)
        assertEquals(10, settings.maxStorageGigabytes)
        assertTrue(settings.isAutoRecordingEnabled)
        assertEquals(30, settings.disconnectGracePeriodSeconds)
    }

    // 2. Settings persist and are restored correctly
    @Test
    fun `test 2 - settings persist and are restored correctly`() = runBlocking {
        val updateRes = repository.updateSettings {
            it.copy(
                resolution = VideoResolution.R_720P,
                frameRate = 60,
                segmentDurationMinutes = 5,
                isAudioEnabled = false,
                isLoopRecordingEnabled = false,
                maxStorageGigabytes = 20,
                isAutoRecordingEnabled = false,
                disconnectGracePeriodSeconds = 15
            )
        }
        assertTrue(updateRes is AppResult.Success)

        // Simulate app/repository restart with new repository instance reading from same backing store
        val reloadedRepo = SharedPreferencesSettingsRepository(fakePrefs, Dispatchers.Unconfined)
        val restored = reloadedRepo.getSettings()

        assertEquals(VideoResolution.R_720P, restored.resolution)
        assertEquals(60, restored.frameRate)
        assertEquals(5, restored.segmentDurationMinutes)
        assertFalse(restored.isAudioEnabled)
        assertFalse(restored.isLoopRecordingEnabled)
        assertEquals(20, restored.maxStorageGigabytes)
        assertFalse(restored.isAutoRecordingEnabled)
        assertEquals(15, restored.disconnectGracePeriodSeconds)
    }

    // 3. Invalid values are rejected or safely normalized
    @Test
    fun `test 3 - invalid values are rejected or safely normalized`() = runBlocking {
        // Out-of-bounds frame rate rejected
        val badFps = repository.updateSettings { it.copy(frameRate = 120) }
        assertTrue("Frame rate > 60 must be rejected", badFps is AppResult.Failure)

        // Out-of-bounds segment duration rejected
        val badDuration = repository.updateSettings { it.copy(segmentDurationMinutes = 0) }
        assertTrue("Segment duration 0 must be rejected", badDuration is AppResult.Failure)

        // Direct sanitize normalizes corrupted values to safe defaults
        val corrupt = DashCamSettings(
            frameRate = -10,
            segmentDurationMinutes = 99,
            maxStorageGigabytes = -5,
            disconnectGracePeriodSeconds = -50
        ).sanitize()

        assertEquals(DashCamSettings.DEFAULT_FRAME_RATE, corrupt.frameRate)
        assertEquals(DashCamSettings.DEFAULT_SEGMENT_DURATION_MINUTES, corrupt.segmentDurationMinutes)
        assertEquals(DashCamSettings.DEFAULT_MAX_STORAGE_GB, corrupt.maxStorageGigabytes)
        assertEquals(DashCamSettings.DEFAULT_DISCONNECT_GRACE_PERIOD_SECONDS, corrupt.disconnectGracePeriodSeconds)
    }

    // 4. Automatic recording preference is respected by charging workflow
    @Test
    fun `test 4 - automatic recording preference is respected by charging workflow`() = runBlocking {
        repository.updateSettings { it.copy(isAutoRecordingEnabled = false) }

        val fakeDetector = FakeChargingStateDetector(
            initialStatus = ChargingStatus(isConnected = false, powerSource = PowerSource.NONE)
        )
        val fakeController = FakeRecordingController()
        val fakePermissionChecker = FakeCameraStartPermissionChecker(isAppInForeground = true, hasCameraPermission = true)
        val fakeScheduler = TestGracePeriodScheduler()

        val coordinator = AutoRecordingCoordinator(
            chargingDetector = fakeDetector,
            recordingController = fakeController,
            preferences = repository, // SharedPreferencesSettingsRepository implements AutoRecordingPreferences!
            permissionChecker = fakePermissionChecker,
            scheduler = fakeScheduler,
            coroutineScope = testScope
        )

        coordinator.start()
        fakeDetector.emitStatus(isConnected = true, powerSource = PowerSource.AC)
        delay(50)

        assertEquals("Recording must not start when auto-recording is disabled in settings", 0, fakeController.startRecordingCalls.size)
        assertEquals(BlockedStartReason.AutoRecordingDisabled, coordinator.state.value.lastBlockedReason)

        coordinator.stop()
    }

    // 5. Loop-recording disablement prevents automatic loop cleanup
    @Test
    fun `test 5 - loop recording disablement prevents automatic loop cleanup`() = runBlocking {
        val metadataRepo = MemoryRecordingMetadataRepository()
        val file1 = File(tempDir, "DASHCAM_seg1.mp4").apply { writeBytes(ByteArray(20_000)) }
        val session = RecordingSession("sess_l", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val seg1 = VideoSegment(
            id = "seg1",
            sessionId = session.id,
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = file1.length(),
            mediaLocation = file1.absolutePath
        )
        metadataRepo.saveSession(session)
        metadataRepo.saveSegment(seg1)

        val loopManager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(
                maxStorageBytes = 10_000L, // requires eviction (20k > 10k)
                minFreeSpaceBytes = 1_000L,
                isLoopRecordingEnabled = false // LOOP RECORDING DISABLED!
            ),
            freeSpaceProvider = { 100_000L }
        )

        val cleanupRes = loopManager.enforceRetention()
        assertTrue("Must fail with StorageFull when loop recording is disabled and budget exceeded", cleanupRes is AppResult.Failure)
        assertTrue((cleanupRes as AppResult.Failure).error is AppError.StorageFull)
        assertTrue("Existing file must NOT be deleted when loop recording is disabled", file1.exists())
    }

    // 6. Protected footage remains excluded from cleanup
    @Test
    fun `test 6 - protected footage remains excluded from cleanup`() = runBlocking {
        val metadataRepo = MemoryRecordingMetadataRepository()
        val fProt = File(tempDir, "DASHCAM_prot.mp4").apply { writeBytes(ByteArray(20_000)) }
        val fUnprot = File(tempDir, "DASHCAM_unprot.mp4").apply { writeBytes(ByteArray(20_000)) }

        val session = RecordingSession("sess_p", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val sProt = VideoSegment(
            id = "sp",
            sessionId = session.id,
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = fProt.length(),
            isProtected = true,
            mediaLocation = fProt.absolutePath
        )
        val sUnprot = VideoSegment(
            id = "su",
            sessionId = session.id,
            sequenceNumber = 1,
            startTimestampUtc = 2000L,
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = fUnprot.length(),
            isProtected = false,
            mediaLocation = fUnprot.absolutePath
        )
        metadataRepo.saveSession(session)
        metadataRepo.saveSegment(sProt)
        metadataRepo.saveSegment(sUnprot)

        val loopManager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(
                maxStorageBytes = 25_000L,
                minFreeSpaceBytes = 1_000L,
                targetHeadroomBytes = 1_000L,
                isLoopRecordingEnabled = true
            ),
            freeSpaceProvider = { 100_000L }
        )

        val res = loopManager.enforceRetention()
        assertTrue(res is AppResult.Success)
        assertTrue("Protected file must remain intact", fProt.exists())
        assertFalse("Unprotected file should be evicted", fUnprot.exists())
    }

    // 7. Unsupported camera configurations are handled safely
    @Test
    fun `test 7 - unsupported camera configurations are handled safely`() {
        val badConfig = RecordingConfiguration(
            frameRate = 120, // unsupported
            segmentDurationSeconds = 0 // invalid
        )
        val validation = badConfig.validate()
        assertTrue(validation is AppResult.Failure)
    }

    // 8. Settings changes during recording are applied at documented safe point
    @Test
    fun `test 8 - settings changes during recording report deferred notice`() = runBlocking {
        val recStateFlow = MutableStateFlow<RecordingState>(
            RecordingState.Recording(
                session = RecordingSession("sess_active", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration()),
                activeSegment = VideoSegment("seg_active", "sess_active", 0, 1000L)
            )
        )

        val holder = SettingsStateHolder(
            settingsRepository = repository,
            recordingStateFlow = recStateFlow,
            storageDirectory = tempDir,
            coroutineScope = testScope
        )
        delay(50)

        assertTrue(holder.uiState.value.isRecordingActive)

        holder.setResolution(VideoResolution.R_720P)
        delay(50)

        val msg = holder.uiState.value.userMessage
        assertNotNull(msg)
        assertTrue("Notice must inform user that setting applies at next session or segment boundary", msg!!.contains("next recording session or segment boundary"))
    }

    // 9. Audio preference respects microphone permission state
    @Test
    fun `test 9 - audio preference respects microphone permission state`() = runBlocking {
        var permissionRequested = false
        val holder = SettingsStateHolder(
            settingsRepository = repository,
            recordingStateFlow = MutableStateFlow(RecordingState.Idle),
            storageDirectory = tempDir,
            permissionChecker = { false }, // permission denied
            coroutineScope = testScope
        )
        delay(50)

        holder.setAudioEnabled(true) {
            permissionRequested = true
        }
        delay(50)

        assertTrue("Permission launcher must be requested when permission missing", permissionRequested)
    }

    // 10. Persistence failures are surfaced without falsely reporting success
    @Test
    fun `test 10 - persistence failures are surfaced without falsely reporting success`() = runBlocking {
        repository.failOnWrite = true

        val holder = SettingsStateHolder(
            settingsRepository = repository,
            recordingStateFlow = MutableStateFlow(RecordingState.Idle),
            storageDirectory = tempDir,
            coroutineScope = testScope
        )
        delay(50)

        holder.setResolution(VideoResolution.R_720P)
        delay(50)

        val msg = holder.uiState.value.userMessage
        assertNotNull(msg)
        assertTrue("Must surface failure message", msg!!.contains("Failed to save setting"))
    }

    // 11. Existing recordings are not deleted simply by changing settings
    @Test
    fun `test 11 - existing recordings are not deleted simply by changing settings`() = runBlocking {
        val existingFile = File(tempDir, "DASHCAM_valuable.mp4").apply { writeBytes(ByteArray(5000)) }

        val holder = SettingsStateHolder(
            settingsRepository = repository,
            recordingStateFlow = MutableStateFlow(RecordingState.Idle),
            storageDirectory = tempDir,
            coroutineScope = testScope
        )
        delay(50)

        holder.setMaxStorageGigabytes(5)
        holder.setLoopRecordingEnabled(false)
        holder.setResolution(VideoResolution.R_720P)
        delay(50)

        assertTrue("Existing recordings must never be deleted merely by modifying settings", existingFile.exists())
    }

    // 12. UI state reflects persisted preferences after screen recreation
    @Test
    fun `test 12 - UI state reflects persisted preferences after screen recreation`() = runBlocking {
        repository.updateSettings {
            it.copy(
                resolution = VideoResolution.R_720P,
                frameRate = 24,
                segmentDurationMinutes = 10,
                maxStorageGigabytes = 50
            )
        }

        // Recreate StateHolder (simulating navigating away and reopening settings screen)
        val recreatedHolder = SettingsStateHolder(
            settingsRepository = repository,
            recordingStateFlow = MutableStateFlow(RecordingState.Idle),
            storageDirectory = tempDir,
            coroutineScope = testScope
        )
        delay(50)

        val state = recreatedHolder.uiState.value
        assertEquals(VideoResolution.R_720P, state.settings.resolution)
        assertEquals(24, state.settings.frameRate)
        assertEquals(10, state.settings.segmentDurationMinutes)
        assertEquals(50, state.settings.maxStorageGigabytes)
    }
}
