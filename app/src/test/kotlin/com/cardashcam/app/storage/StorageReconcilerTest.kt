package com.cardashcam.app.storage

import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.storage.StorageReconciler
import com.cardashcam.app.domain.models.SegmentStatus
import com.cardashcam.app.domain.models.VideoSegment
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StorageReconcilerTest {

    private lateinit var tempDir: File
    private lateinit var metadataRepo: MemoryRecordingMetadataRepository
    private lateinit var reconciler: StorageReconciler

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("reconciler_test").toFile()
        metadataRepo = MemoryRecordingMetadataRepository()
        reconciler = StorageReconciler(metadataRepo, tempDir)
    }

    @After
    fun teardown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `test orphaned staging files from dead processes are cleaned up`() = runBlocking {
        // Abandoned staging file on disk (not in active set)
        val orphanTmp = File(tempDir, "DASHCAM_20261102_120000_seq0_dead01.tmp.mp4")
        orphanTmp.writeBytes(ByteArray(1024))

        // Active staging file (in active set)
        val activeTmp = File(tempDir, "DASHCAM_20261102_120010_seq1_active02.tmp.mp4")
        activeTmp.writeBytes(ByteArray(1024))

        val report = reconciler.reconcile(activeSegmentIds = setOf("active02"))
        assertTrue(report is AppResult.Success)
        val data = (report as AppResult.Success).data

        assertEquals(1, data.orphanedStagingFilesCleaned)
        assertFalse("Orphaned tmp file must be deleted", orphanTmp.exists())
        assertTrue("Active tmp file must be preserved", activeTmp.exists())
    }

    @Test
    fun `test unindexed valid mp4 file on disk is recovered into database`() = runBlocking {
        // Valid finalized MP4 exists on disk but never inserted into DB
        val unindexedFile = File(tempDir, "DASHCAM_20261102_120000_seq0_unindexed.mp4")
        unindexedFile.writeBytes(ByteArray(2048))

        val report = reconciler.reconcile()
        assertTrue(report is AppResult.Success)
        val data = (report as AppResult.Success).data

        assertEquals(1, data.unindexedFilesRecovered)

        // Verify it was added to database as RECOVERED
        val all = (metadataRepo.getAllSegments() as AppResult.Success).data
        assertEquals(1, all.size)
        val recovered = all.first()
        assertEquals(SegmentStatus.RECOVERED, recovered.status)
        assertEquals(unindexedFile.absolutePath, recovered.mediaLocation)
        assertEquals(2048L, recovered.fileSizeBytes)
    }

    @Test
    fun `test missing file referenced in database is marked CORRUPTED`() = runBlocking {
        // DB has a segment pointing to a nonexistent file
        val missingLocation = File(tempDir, "DASHCAM_missing.mp4").absolutePath
        val segment = VideoSegment(
            id = "seg_missing",
            sessionId = "session_1",
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            mediaLocation = missingLocation,
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 5000L,
            durationMs = 10_000L
        )
        metadataRepo.saveSegment(segment)

        val report = reconciler.reconcile()
        assertTrue(report is AppResult.Success)
        val data = (report as AppResult.Success).data

        assertEquals(1, data.missingFilesMarkedCorrupted)

        val updated = (metadataRepo.getSegment("seg_missing") as AppResult.Success).data
        assertNotNull(updated)
        assertEquals(SegmentStatus.CORRUPTED, updated!!.status)
    }

    @Test
    fun `test in-progress segment from crashed session is recovered if file exists`() = runBlocking {
        val file = File(tempDir, "DASHCAM_crashed.mp4")
        file.writeBytes(ByteArray(4096))

        val segment = VideoSegment(
            id = "seg_crashed",
            sessionId = "session_dead",
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            mediaLocation = file.absolutePath,
            status = SegmentStatus.IN_PROGRESS
        )
        metadataRepo.saveSegment(segment)

        val report = reconciler.reconcile()
        assertTrue(report is AppResult.Success)

        val updated = (metadataRepo.getSegment("seg_crashed") as AppResult.Success).data
        assertNotNull(updated)
        assertEquals(SegmentStatus.RECOVERED, updated!!.status)
    }
}
