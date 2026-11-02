package com.cardashcam.app.storage

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.storage.ProductionRecordingStorageRepository
import com.cardashcam.app.data.local.storage.StorageBudgetConfig
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.recording.OutputFileManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RecordingStorageRepositoryTest {

    private lateinit var tempDir: File
    private lateinit var metadataRepo: MemoryRecordingMetadataRepository
    private lateinit var outputFileManager: OutputFileManager
    private lateinit var repository: ProductionRecordingStorageRepository

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("storage_repo_test").toFile()
        metadataRepo = MemoryRecordingMetadataRepository()
        outputFileManager = OutputFileManager(tempDir)
        repository = ProductionRecordingStorageRepository(
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(
                maxStorageBytes = 10_000L,
                minFreeSpaceBytes = 1_000L
            ),
            freeSpaceProvider = { 50_000L }
        )
    }

    @After
    fun teardown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `test unique output allocation produces staging file with unique name`() {
        val file1Result = repository.allocateStagingDestination(0, 1000L)
        val file2Result = repository.allocateStagingDestination(1, 1000L)

        assertTrue(file1Result is AppResult.Success)
        assertTrue(file2Result is AppResult.Success)

        val file1 = (file1Result as AppResult.Success).data
        val file2 = (file2Result as AppResult.Success).data

        assertNotEquals(file1.name, file2.name)
        assertTrue(file1.name.endsWith(OutputFileManager.STAGING_SUFFIX))
        assertTrue(file2.name.endsWith(OutputFileManager.STAGING_SUFFIX))
    }

    @Test
    fun `test rejection of incomplete or empty segments as completed recordings`() = runBlocking {
        val staging = File(tempDir, "DASHCAM_test_seq0_abc.tmp.mp4")
        staging.createNewFile() // 0 bytes

        val finalizeResult = repository.finalizeSegmentFile(staging, isSuccessful = true)
        // 0-byte file must be rejected as failure and quarantined
        assertTrue(finalizeResult is AppResult.Failure)
        assertFalse("Staging file must not remain", staging.exists())
        assertTrue("File must be quarantined to .corrupted.mp4", File(tempDir, "DASHCAM_test_seq0_abc.corrupted.mp4").exists())
    }

    @Test
    fun `test registration of valid finalized segment persists in repository`() = runBlocking {
        val validFile = File(tempDir, "DASHCAM_valid.mp4")
        validFile.writeBytes(ByteArray(2048))

        val session = RecordingSession(
            id = "sess_1",
            startTimestampUtc = 1000L,
            trigger = RecordingTrigger.MANUAL,
            configuration = RecordingConfiguration()
        )

        val segment = VideoSegment(
            id = "seg_valid",
            sessionId = session.id,
            sequenceNumber = 0,
            startTimestampUtc = 1000L
        )

        val regResult = repository.registerFinalizedSegment(session, segment, validFile)
        assertTrue(regResult is AppResult.Success)
        val registered = (regResult as AppResult.Success).data

        assertEquals(SegmentStatus.COMPLETED, registered.status)
        assertEquals(2048L, registered.fileSizeBytes)
        assertEquals(validFile.absolutePath, registered.mediaLocation)

        // Verify retrievable from repository
        val fetched = (repository.getRecording("seg_valid") as AppResult.Success).data
        assertNotNull(fetched)
        assertEquals(2048L, fetched!!.fileSizeBytes)
    }

    @Test
    fun `test protection toggle persists across queries`() = runBlocking {
        val validFile = File(tempDir, "DASHCAM_prot.mp4")
        validFile.writeBytes(ByteArray(1024))

        val session = RecordingSession("sess_p", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg_p", session.id, 0, 1000L)
        repository.registerFinalizedSegment(session, segment, validFile)

        // Initially not protected
        assertFalse((repository.getRecording("seg_p") as AppResult.Success).data!!.isProtected)

        // Mark protected
        val protectResult = repository.markProtected("seg_p", true)
        assertTrue(protectResult is AppResult.Success)
        assertTrue((repository.getRecording("seg_p") as AppResult.Success).data!!.isProtected)

        // Unmark protected
        repository.markProtected("seg_p", false)
        assertFalse((repository.getRecording("seg_p") as AppResult.Success).data!!.isProtected)
    }

    @Test
    fun `test safe deletion physically removes file and purges metadata`() = runBlocking {
        val file = File(tempDir, "DASHCAM_delete_me.mp4")
        file.writeBytes(ByteArray(1024))

        val session = RecordingSession("sess_d", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg_d", session.id, 0, 1000L)
        repository.registerFinalizedSegment(session, segment, file)

        assertTrue(file.exists())
        assertNotNull((repository.getRecording("seg_d") as AppResult.Success).data)

        val deleteResult = repository.deleteSegment("seg_d")
        assertTrue(deleteResult is AppResult.Success)

        // Physically deleted from disk
        assertFalse(file.exists())
        // Purged from metadata
        assertNull((repository.getRecording("seg_d") as AppResult.Success).data)
    }

    @Test
    fun `test deletion fails when segment is protected`() = runBlocking {
        val file = File(tempDir, "DASHCAM_protected.mp4")
        file.writeBytes(ByteArray(1024))

        val session = RecordingSession("sess_p", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg_p", session.id, 0, 1000L, isProtected = true)
        repository.registerFinalizedSegment(session, segment, file)
        repository.markProtected("seg_p", true)

        val deleteResult = repository.deleteSegment("seg_p")
        assertTrue(deleteResult is AppResult.Failure)
        assertTrue((deleteResult as AppResult.Failure).error is AppError.StoragePolicyViolation)
        assertTrue(file.exists())
    }

    @Test
    fun `test deletion fails when segment is in active segment set`() = runBlocking {
        val file = File(tempDir, "DASHCAM_in_use.mp4")
        file.writeBytes(ByteArray(1024))

        val session = RecordingSession("sess_u", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg_u", session.id, 0, 1000L, isProtected = false)
        repository.registerFinalizedSegment(session, segment, file)

        val deleteResult = repository.deleteSegment("seg_u", inUseSegmentIds = setOf("seg_u"))
        assertTrue(deleteResult is AppResult.Failure)
        assertTrue((deleteResult as AppResult.Failure).error is AppError.StoragePolicyViolation)
        assertTrue(file.exists())
    }

    @Test
    fun `test database failure during registration returns failure result`() = runBlocking {
        val file = File(tempDir, "DASHCAM_db_fail.mp4")
        file.writeBytes(ByteArray(1024))

        metadataRepo.failOnSave = true

        val session = RecordingSession("sess_f", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg_f", session.id, 0, 1000L)

        val result = repository.registerFinalizedSegment(session, segment, file)
        assertTrue(result is AppResult.Failure)
        assertTrue((result as AppResult.Failure).error is AppError.StorageUnavailable)
    }

    @Test
    fun `test allocation fails with StorageFull when free space drops below threshold`() {
        val lowSpaceRepo = ProductionRecordingStorageRepository(
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(minFreeSpaceBytes = 5000L),
            freeSpaceProvider = { 1000L } // only 1000 available, min required 5000
        )

        val allocResult = lowSpaceRepo.allocateStagingDestination(0, 1000L)
        assertTrue(allocResult is AppResult.Failure)
        assertTrue((allocResult as AppResult.Failure).error is AppError.StorageFull)
    }
}
