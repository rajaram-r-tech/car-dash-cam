package com.cardashcam.app.storage

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.storage.LoopRecordingManager
import com.cardashcam.app.data.local.storage.StorageBudgetConfig
import com.cardashcam.app.domain.models.SegmentStatus
import com.cardashcam.app.domain.models.VideoSegment
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LoopRecordingManagerTest {

    private lateinit var tempDir: File
    private lateinit var metadataRepo: MemoryRecordingMetadataRepository

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("loop_recording_test").toFile()
        metadataRepo = MemoryRecordingMetadataRepository()
    }

    @After
    fun teardown() {
        tempDir.deleteRecursively()
    }

    private fun createTestSegmentFile(
        id: String,
        seq: Int,
        timestamp: Long,
        sizeBytes: Long,
        isProtected: Boolean = false,
        status: SegmentStatus = SegmentStatus.COMPLETED
    ): VideoSegment {
        val file = File(tempDir, "DASHCAM_${timestamp}_seq${seq}_$id.mp4")
        file.writeBytes(ByteArray(sizeBytes.toInt().coerceAtMost(1024 * 1024))) // write small bytes to disk, simulate size in metadata
        val segment = VideoSegment(
            id = id,
            sessionId = "session_1",
            sequenceNumber = seq,
            startTimestampUtc = timestamp,
            endTimestampUtc = timestamp + 10_000,
            mediaLocation = file.absolutePath,
            status = status,
            fileSizeBytes = sizeBytes,
            durationMs = 10_000,
            isProtected = isProtected
        )
        return segment
    }

    @Test
    fun `test oldest-first retention selects oldest segments first`() = runBlocking {
        // Setup 3 segments with timestamps 1000, 2000, 3000, each 500MB
        val seg1 = createTestSegmentFile("seg1", 0, 1000L, 500L)
        val seg2 = createTestSegmentFile("seg2", 1, 2000L, 500L)
        val seg3 = createTestSegmentFile("seg3", 2, 3000L, 500L)

        metadataRepo.saveSegment(seg1)
        metadataRepo.saveSegment(seg2)
        metadataRepo.saveSegment(seg3)

        // Config: maxStorage 1100, targetHeadroom 200 -> target is 900. Total is 1500.
        // Needs to delete seg1 (oldest, 500MB) -> remaining 1000. Still > 900 -> delete seg2 (500MB) -> remaining 500 <= 900.
        val config = StorageBudgetConfig(
            maxStorageBytes = 1100L,
            minFreeSpaceBytes = 100L,
            targetHeadroomBytes = 200L
        )

        var freeSpace = 500L
        val manager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = config,
            freeSpaceProvider = { freeSpace }
        )

        val result = manager.enforceRetention()
        assertTrue(result is AppResult.Success)
        val cleanup = (result as AppResult.Success).data
        assertEquals(2, cleanup.deletedSegmentsCount)
        assertEquals(1000L, cleanup.freedBytes)

        // Verify seg1 and seg2 deleted, seg3 remains
        assertNull(metadataRepo.getSegment("seg1").let { (it as AppResult.Success).data })
        assertNull(metadataRepo.getSegment("seg2").let { (it as AppResult.Success).data })
        assertNotNull(metadataRepo.getSegment("seg3").let { (it as AppResult.Success).data })
    }

    @Test
    fun `test protected footage is NEVER deleted during loop cleanup`() = runBlocking {
        // seg1 is oldest (timestamp 1000), but PROTECTED
        val seg1 = createTestSegmentFile("seg1", 0, 1000L, 500L, isProtected = true)
        // seg2 is newer (timestamp 2000), unprotected
        val seg2 = createTestSegmentFile("seg2", 1, 2000L, 500L, isProtected = false)

        metadataRepo.saveSegment(seg1)
        metadataRepo.saveSegment(seg2)

        val config = StorageBudgetConfig(
            maxStorageBytes = 600L,
            minFreeSpaceBytes = 100L,
            targetHeadroomBytes = 200L
        )

        val manager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = config,
            freeSpaceProvider = { 500L }
        )

        val result = manager.enforceRetention()
        assertTrue(result is AppResult.Success)

        // Protected seg1 MUST be preserved!
        val preservedSeg1 = (metadataRepo.getSegment("seg1") as AppResult.Success).data
        assertNotNull(preservedSeg1)
        assertTrue(preservedSeg1!!.isProtected)

        // Unprotected seg2 was deleted
        val deletedSeg2 = (metadataRepo.getSegment("seg2") as AppResult.Success).data
        assertNull(deletedSeg2)
    }

    @Test
    fun `test active and staging files are excluded from retention eviction`() = runBlocking {
        val seg1 = createTestSegmentFile("seg_active", 0, 1000L, 500L)
        val seg2 = createTestSegmentFile("seg_old", 1, 2000L, 500L)

        metadataRepo.saveSegment(seg1)
        metadataRepo.saveSegment(seg2)

        val config = StorageBudgetConfig(
            maxStorageBytes = 600L,
            minFreeSpaceBytes = 100L,
            targetHeadroomBytes = 200L
        )

        val manager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = config,
            freeSpaceProvider = { 500L }
        )

        // Pass seg_active in inUseSegmentIds
        val result = manager.enforceRetention(inUseSegmentIds = setOf("seg_active"))
        assertTrue(result is AppResult.Success)

        // Active segment must remain intact
        assertNotNull((metadataRepo.getSegment("seg_active") as AppResult.Success).data)
        // seg_old was deleted
        assertNull((metadataRepo.getSegment("seg_old") as AppResult.Success).data)
    }

    @Test
    fun `test storage exhaustion when all remaining files are protected returns explicit error`() = runBlocking {
        // 2 files, both protected
        val seg1 = createTestSegmentFile("seg1", 0, 1000L, 500L, isProtected = true)
        val seg2 = createTestSegmentFile("seg2", 1, 2000L, 500L, isProtected = true)

        metadataRepo.saveSegment(seg1)
        metadataRepo.saveSegment(seg2)

        val config = StorageBudgetConfig(
            maxStorageBytes = 600L, // requires cleanup since 1000 > 600
            minFreeSpaceBytes = 100L,
            targetHeadroomBytes = 200L
        )

        val manager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = config,
            freeSpaceProvider = { 500L }
        )

        val result = manager.enforceRetention()
        // Must fail with StorageFull error; NEVER delete protected clips!
        assertTrue(result is AppResult.Failure)
        val error = (result as AppResult.Failure).error
        assertTrue(error is AppError.StorageFull)

        // Both files remain protected and untouched
        assertNotNull((metadataRepo.getSegment("seg1") as AppResult.Success).data)
        assertNotNull((metadataRepo.getSegment("seg2") as AppResult.Success).data)
    }

    @Test
    fun `test concurrent cleanup requests are serialized and idempotent`() = runBlocking {
        val seg1 = createTestSegmentFile("seg1", 0, 1000L, 500L)
        val seg2 = createTestSegmentFile("seg2", 1, 2000L, 500L)
        metadataRepo.saveSegment(seg1)
        metadataRepo.saveSegment(seg2)

        val config = StorageBudgetConfig(
            maxStorageBytes = 600L,
            minFreeSpaceBytes = 100L,
            targetHeadroomBytes = 50L
        )

        val manager = LoopRecordingManager(
            metadataRepository = metadataRepo,
            storageDir = tempDir,
            budgetConfig = config,
            freeSpaceProvider = { 500L }
        )

        // Launch 5 concurrent cleanup requests
        val jobs = (1..5).map {
            async { manager.enforceRetention() }
        }

        val results = jobs.awaitAll()
        assertTrue(results.all { it is AppResult.Success })

        // One segment was deleted, one remains, total managed bytes is 500
        val remaining = (metadataRepo.getAllSegments() as AppResult.Success).data
        assertEquals(1, remaining.size)
        assertEquals("seg2", remaining.first().id)
    }
}
