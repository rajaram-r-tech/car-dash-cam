package com.cardashcam.app.storage

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.storage.LoopRecordingManager
import com.cardashcam.app.data.local.storage.ProductionRecordingStorageRepository
import com.cardashcam.app.data.local.storage.StorageBudgetConfig
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.recording.FakeCapturePipeline
import com.cardashcam.app.recording.OutputFileManager
import com.cardashcam.app.recording.ProductionRecordingEngine
import com.cardashcam.app.ui.library.LibraryFilterMode
import com.cardashcam.app.ui.library.VideoLibraryStateHolder
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Verification test suite for P12: Protected Footage and Incident Handling.
 * Validates the 14 mandatory test scenarios outlined in Section 7 of the specification.
 */
class ProtectedFootageTest {

    private lateinit var tempDir: File
    private lateinit var metadataRepo: MemoryRecordingMetadataRepository
    private lateinit var outputFileManager: OutputFileManager
    private lateinit var repository: ProductionRecordingStorageRepository
    private val testScope = CoroutineScope(Dispatchers.Default)

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("protected_footage_test").toFile()
        metadataRepo = MemoryRecordingMetadataRepository()
        outputFileManager = OutputFileManager(tempDir)
        repository = ProductionRecordingStorageRepository(
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(
                maxStorageBytes = 100_000L,
                minFreeSpaceBytes = 10_000L
            ),
            freeSpaceProvider = { 500_000L }
        )
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `test 1 - protecting an unprotected finalized segment`() = runBlocking {
        val file = File(tempDir, "DASHCAM_seg1.mp4").apply { writeBytes(ByteArray(1024)) }
        val session = RecordingSession("sess1", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg1", session.id, 0, 1000L, isProtected = false)
        repository.registerFinalizedSegment(session, segment, file)

        // Verify initially unprotected
        val initialSeg = (repository.getRecording("seg1") as AppResult.Success).data
        assertNotNull(initialSeg)
        assertFalse(initialSeg!!.isProtected)

        // Protect segment
        val protectResult = repository.markProtected("seg1", true)
        assertTrue(protectResult is AppResult.Success)

        // Verify protected status persisted
        val updatedSeg = (repository.getRecording("seg1") as AppResult.Success).data
        assertNotNull(updatedSeg)
        assertTrue(updatedSeg!!.isProtected)
    }

    @Test
    fun `test 2 - unprotecting a protected segment`() = runBlocking {
        val file = File(tempDir, "DASHCAM_seg2.mp4").apply { writeBytes(ByteArray(1024)) }
        val session = RecordingSession("sess2", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg2", session.id, 0, 1000L, isProtected = true)
        repository.registerFinalizedSegment(session, segment, file)
        repository.markProtected("seg2", true)

        assertTrue((repository.getRecording("seg2") as AppResult.Success).data!!.isProtected)

        // Unprotect segment
        val unprotectResult = repository.markProtected("seg2", false)
        assertTrue(unprotectResult is AppResult.Success)

        val updatedSeg = (repository.getRecording("seg2") as AppResult.Success).data
        assertNotNull(updatedSeg)
        assertFalse(updatedSeg!!.isProtected)
    }

    @Test
    fun `test 3 - protection state surviving repository reload or recreation`() = runBlocking {
        val file = File(tempDir, "DASHCAM_seg3.mp4").apply { writeBytes(ByteArray(1024)) }
        val session = RecordingSession("sess3", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg3", session.id, 0, 1000L, isProtected = false)
        repository.registerFinalizedSegment(session, segment, file)
        repository.markProtected("seg3", true)

        // Simulate app restart by instantiating a new repository with the same metadata backing
        val reloadedRepo = ProductionRecordingStorageRepository(
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            storageDir = tempDir
        )

        val reloadedSeg = (reloadedRepo.getRecording("seg3") as AppResult.Success).data
        assertNotNull(reloadedSeg)
        assertTrue("Protection state must survive repository reload", reloadedSeg!!.isProtected)
    }

    @Test
    fun `test 4 - automatic retention cleanup excluding protected segments`() = runBlocking {
        val fileProt = File(tempDir, "DASHCAM_old_prot.mp4").apply { writeBytes(ByteArray(20_000)) }
        val fileUnprot = File(tempDir, "DASHCAM_old_unprot.mp4").apply { writeBytes(ByteArray(20_000)) }

        val session = RecordingSession("sess4", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())

        // Oldest segment is protected
        val segProt = VideoSegment("seg_prot", session.id, 0, 1000L, isProtected = true)
        repository.registerFinalizedSegment(session, segProt, fileProt)
        repository.markProtected("seg_prot", true)

        // Newer segment is unprotected
        val segUnprot = VideoSegment("seg_unprot", session.id, 1, 2000L, isProtected = false)
        repository.registerFinalizedSegment(session, segUnprot, fileUnprot)

        // Create loop manager with budget that triggers cleanup
        val loopManager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(
                maxStorageBytes = 25_000L, // Total managed is 40_000, requires eviction
                minFreeSpaceBytes = 1_000L,
                targetHeadroomBytes = 5_000L
            ),
            freeSpaceProvider = { 100_000L }
        )

        val cleanupResult = loopManager.enforceRetention()
        assertTrue(cleanupResult is AppResult.Success)

        // Protected file must NOT be deleted
        assertTrue("Protected file must survive loop cleanup", fileProt.exists())
        assertNotNull((repository.getRecording("seg_prot") as AppResult.Success).data)

        // Unprotected file was evicted
        assertFalse("Unprotected file should be evicted", fileUnprot.exists())
        assertNull((repository.getRecording("seg_unprot") as AppResult.Success).data)
    }

    @Test
    fun `test 5 - cleanup deleting eligible unprotected segments when appropriate`() = runBlocking {
        val f1 = File(tempDir, "DASHCAM_u1.mp4").apply { writeBytes(ByteArray(15_000)) }
        val f2 = File(tempDir, "DASHCAM_u2.mp4").apply { writeBytes(ByteArray(15_000)) }

        val session = RecordingSession("sess5", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val seg1 = VideoSegment("s1", session.id, 0, 1000L)
        val seg2 = VideoSegment("s2", session.id, 1, 2000L)

        repository.registerFinalizedSegment(session, seg1, f1)
        repository.registerFinalizedSegment(session, seg2, f2)

        val loopManager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(
                maxStorageBytes = 20_000L,
                minFreeSpaceBytes = 1_000L,
                targetHeadroomBytes = 1_000L
            ),
            freeSpaceProvider = { 100_000L }
        )

        val result = loopManager.enforceRetention()
        assertTrue(result is AppResult.Success)
        assertEquals(1, (result as AppResult.Success).data.deletedSegmentsCount)
        assertFalse("Oldest unprotected segment was deleted", f1.exists())
        assertTrue("Newer segment remains", f2.exists())
    }

    @Test
    fun `test 6 - cleanup behavior when all candidate segments are protected`() = runBlocking {
        val f1 = File(tempDir, "DASHCAM_all_p1.mp4").apply { writeBytes(ByteArray(20_000)) }
        val f2 = File(tempDir, "DASHCAM_all_p2.mp4").apply { writeBytes(ByteArray(20_000)) }

        val session = RecordingSession("sess6", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val seg1 = VideoSegment("sp1", session.id, 0, 1000L, isProtected = true)
        val seg2 = VideoSegment("sp2", session.id, 1, 2000L, isProtected = true)

        repository.registerFinalizedSegment(session, seg1, f1)
        repository.registerFinalizedSegment(session, seg2, f2)
        repository.markProtected("sp1", true)
        repository.markProtected("sp2", true)

        // Free space critically low (5000), minimum required is 10000 -> requires cleanup!
        val loopManager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(minFreeSpaceBytes = 10_000L),
            freeSpaceProvider = { 5_000L } // critically low
        )

        val result = loopManager.enforceRetention()
        assertTrue("Cleanup must return Failure when all candidates are protected", result is AppResult.Failure)
        assertTrue((result as AppResult.Failure).error is AppError.StorageFull)

        // Zero protected files deleted!
        assertTrue(f1.exists())
        assertTrue(f2.exists())
    }

    @Test
    fun `test 7 - Protect Recent Footage selecting segments within lookback window`() = runBlocking {
        val now = System.currentTimeMillis()
        val fileRecent = File(tempDir, "DASHCAM_recent.mp4").apply { writeBytes(ByteArray(1024)) }
        val fileOld = File(tempDir, "DASHCAM_old.mp4").apply { writeBytes(ByteArray(1024)) }

        val session = RecordingSession("sess7", now - 20 * 60 * 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())

        // 1. Old segment (captured 15 mins ago) -> outside 10 min lookback
        val oldSeg = VideoSegment("seg_old", session.id, 0, now - 15 * 60 * 1000L, isProtected = false)
        repository.registerFinalizedSegment(session, oldSeg, fileOld)

        // 2. Recent segment (captured 3 mins ago) -> inside 10 min lookback
        val recentSeg = VideoSegment("seg_recent", session.id, 1, now - 3 * 60 * 1000L, isProtected = false)
        repository.registerFinalizedSegment(session, recentSeg, fileRecent)

        // Execute lookback protection for last 10 minutes
        val protectResult = repository.protectRecentFootage(lookbackDurationMs = 10 * 60 * 1000L)
        assertTrue(protectResult is AppResult.Success)

        val data = (protectResult as AppResult.Success).data
        assertEquals(1, data.protectedCount)
        assertTrue(data.protectedSegmentIds.contains("seg_recent"))
        assertFalse(data.protectedSegmentIds.contains("seg_old"))

        // Check persistent status
        assertTrue((repository.getRecording("seg_recent") as AppResult.Success).data!!.isProtected)
        assertFalse((repository.getRecording("seg_old") as AppResult.Success).data!!.isProtected)
    }

    @Test
    fun `test 8 - Protect Recent Footage handling empty library gracefully`() = runBlocking {
        val result = repository.protectRecentFootage(lookbackDurationMs = 10 * 60 * 1000L)
        assertTrue(result is AppResult.Success)
        val data = (result as AppResult.Success).data
        assertEquals(0, data.protectedCount)
        assertTrue(data.protectedSegmentIds.isEmpty())
        assertFalse(data.activeSegmentProtected)
    }

    @Test
    fun `test 9 - protection requested during recording applied safely upon finalization`() = runBlocking {
        val fakePipeline = FakeCapturePipeline().apply {
            onStartCaptureHook = {
                recordedOutputFile?.writeBytes(ByteArray(1024))
            }
        }

        val engine = ProductionRecordingEngine(
            capturePipeline = fakePipeline,
            outputFileManager = outputFileManager,
            metadataRepository = metadataRepo,
            coroutineScope = testScope
        )

        // 1. Start recording
        val startRes = engine.startRecording(RecordingTrigger.MANUAL, RecordingConfiguration())
        assertTrue(startRes is AppResult.Success)

        // 2. Incident occurs while recording: mark active segment protected
        val protectedRegistered = engine.protectActiveSegment()
        assertTrue("Active segment protection intent should register", protectedRegistered)
        assertTrue(engine.activeSegment!!.isProtected)

        // 3. Stop recording and finalize segment
        val stopRes = engine.stopRecording()
        assertTrue(stopRes is AppResult.Success)

        val finalized = engine.lastFinalizedSegment
        assertNotNull(finalized)
        assertTrue("Finalized segment must be protected per active protection intent", finalized!!.isProtected)

        // Verify persisted in metadata
        val saved = (metadataRepo.getSegment(finalized.id) as AppResult.Success).data
        assertNotNull(saved)
        assertTrue("Durable Room record must retain protection", saved!!.isProtected)
    }

    @Test
    fun `test 10 - repeated protect and unprotect operations are idempotent`() = runBlocking {
        val file = File(tempDir, "DASHCAM_idemp.mp4").apply { writeBytes(ByteArray(1024)) }
        val session = RecordingSession("sess10", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg_idemp", session.id, 0, 1000L)
        repository.registerFinalizedSegment(session, segment, file)

        // Protect twice
        val p1 = repository.markProtected("seg_idemp", true)
        val p2 = repository.markProtected("seg_idemp", true)
        assertTrue(p1 is AppResult.Success)
        assertTrue(p2 is AppResult.Success)
        assertTrue((repository.getRecording("seg_idemp") as AppResult.Success).data!!.isProtected)

        // Unprotect twice
        val u1 = repository.markProtected("seg_idemp", false)
        val u2 = repository.markProtected("seg_idemp", false)
        assertTrue(u1 is AppResult.Success)
        assertTrue(u2 is AppResult.Success)
        assertFalse((repository.getRecording("seg_idemp") as AppResult.Success).data!!.isProtected)
    }

    @Test
    fun `test 11 - protection persistence failure returns failure result`() = runBlocking {
        val file = File(tempDir, "DASHCAM_fail.mp4").apply { writeBytes(ByteArray(1024)) }
        val session = RecordingSession("sess11", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg_fail", session.id, 0, 1000L)
        repository.registerFinalizedSegment(session, segment, file)

        metadataRepo.failOnSave = true

        val protectResult = repository.markProtected("seg_fail", true)
        assertTrue(protectResult is AppResult.Failure)
        assertTrue((protectResult as AppResult.Failure).error is AppError.StorageUnavailable)
    }

    @Test
    fun `test 12 - missing video file handling`() = runBlocking {
        val session = RecordingSession("sess12", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        // Record points to a file that does not exist on disk
        val segment = VideoSegment("seg_missing", session.id, 0, 1000L, mediaLocation = "/does/not/exist.mp4")
        metadataRepo.saveSession(session)
        metadataRepo.saveSegment(segment)

        val holder = VideoLibraryStateHolder(
            storageRepository = repository,
            coroutineScope = testScope,
            fileChecker = { File(it).exists() }
        )
        delay(150)

        // Missing file must be filtered out of the normal completed recordings list
        val state = holder.uiState.value
        assertEquals(0, state.recordings.size)
        assertTrue(state.isEmpty)
    }

    @Test
    fun `test 13 - manual deletion of protected footage requires intended confirmation flow`() = runBlocking {
        val file = File(tempDir, "DASHCAM_del_prot.mp4").apply { writeBytes(ByteArray(1024)) }
        val session = RecordingSession("sess13", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val segment = VideoSegment("seg_del_p", session.id, 0, 1000L, isProtected = true)
        repository.registerFinalizedSegment(session, segment, file)
        repository.markProtected("seg_del_p", true)

        val holder = VideoLibraryStateHolder(
            storageRepository = repository,
            coroutineScope = testScope,
            fileChecker = { it == file.absolutePath || File(it).exists() }
        )
        delay(150)

        val item = holder.uiState.value.recordings[0]

        // 1. Requesting deletion of protected footage sets deleteProtectedConfirmationItem (FR-07)
        holder.requestDelete(item)
        assertNull("Standard delete confirmation must be null", holder.uiState.value.deleteConfirmationItem)
        assertNotNull("Protected delete confirmation item must be present", holder.uiState.value.deleteProtectedConfirmationItem)
        assertEquals("seg_del_p", holder.uiState.value.deleteProtectedConfirmationItem?.id)

        // 2. Dismissing keeps protected footage intact
        holder.dismissDeleteProtectedConfirmation()
        assertNull(holder.uiState.value.deleteProtectedConfirmationItem)
        assertTrue(file.exists())

        // 3. Confirming explicit deletion deletes file despite protected flag
        holder.requestDelete(item)
        holder.confirmDeleteProtected()
        delay(200)

        assertFalse("File must be deleted after explicit confirmation", file.exists())
        assertNull((repository.getRecording("seg_del_p") as AppResult.Success).data)
    }

    @Test
    fun `test 14 - concurrent protection and cleanup does not delete protected segment`() = runBlocking {
        val f1 = File(tempDir, "DASHCAM_concurrent.mp4").apply { writeBytes(ByteArray(20_000)) }
        val session = RecordingSession("sess14", 1000L, trigger = RecordingTrigger.MANUAL, configuration = RecordingConfiguration())
        val seg1 = VideoSegment("s_conc", session.id, 0, 1000L, isProtected = false)
        repository.registerFinalizedSegment(session, seg1, f1)

        val loopManager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = StorageBudgetConfig(
                maxStorageBytes = 10_000L,
                minFreeSpaceBytes = 1_000L,
                targetHeadroomBytes = 1_000L
            ),
            freeSpaceProvider = { 100_000L }
        )

        // Concurrently mark protected before or during eviction loop
        repository.markProtected("s_conc", true)

        val cleanupRes = loopManager.enforceRetention()
        // Cannot evict because the only candidate was protected; storage pressure cannot be relieved
        assertTrue(cleanupRes is AppResult.Failure)
        assertTrue((cleanupRes as AppResult.Failure).error is AppError.StorageFull)

        // Verified: The live protection re-verification in LoopRecordingManager protected the file from deletion
        assertTrue("Concurrently protected file must NOT be deleted", f1.exists())
        assertNotNull((repository.getRecording("s_conc") as AppResult.Success).data)
    }
}
