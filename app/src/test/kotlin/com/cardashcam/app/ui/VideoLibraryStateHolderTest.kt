package com.cardashcam.app.ui

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.storage.CleanupResult
import com.cardashcam.app.data.local.storage.ProtectRecentResult
import com.cardashcam.app.data.local.storage.ReconciliationReport
import com.cardashcam.app.data.local.storage.RecordingStorageRepository
import com.cardashcam.app.data.local.storage.StorageUsageMetrics
import com.cardashcam.app.domain.models.*
import com.cardashcam.app.ui.library.RecordingItemUiModel
import com.cardashcam.app.ui.library.VideoLibraryStateHolder
import com.cardashcam.app.ui.player.VideoPlayerStateHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class VideoLibraryStateHolderTest {

    private val testScope = CoroutineScope(Dispatchers.Default)

    private lateinit var mockStorageRepo: FakeRecordingStorageRepository
    private var activeSegmentIds = mutableSetOf<String>()
    private var existingFiles = mutableSetOf<String>()

    @Before
    fun setup() {
        activeSegmentIds.clear()
        existingFiles.clear()
        mockStorageRepo = FakeRecordingStorageRepository()
    }

    private fun createHolder(): VideoLibraryStateHolder {
        return VideoLibraryStateHolder(
            storageRepository = mockStorageRepo,
            activeSegmentProvider = { activeSegmentIds },
            coroutineScope = testScope,
            fileChecker = { path -> existingFiles.any { it == path || File(it).path == File(path).path } }
        )
    }

    @Test
    fun `test 1 - displaying finalized recordings`() = runBlocking {
        val segment = VideoSegment(
            id = "seg_1",
            sessionId = "sess_1",
            sequenceNumber = 0,
            startTimestampUtc = 1700000000000L,
            mediaLocation = "/path/DASHCAM_1.mp4",
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 50_000_000L,
            durationMs = 60_000L
        )
        existingFiles.add("/path/DASHCAM_1.mp4")
        mockStorageRepo.segments.add(segment)

        val holder = createHolder()
        delay(150)

        val state = holder.uiState.value
        assertFalse(state.isLoading)
        assertFalse(state.isEmpty)
        assertEquals(1, state.recordings.size)
        assertEquals("seg_1", state.recordings[0].id)
        assertEquals("DASHCAM_1.mp4", state.recordings[0].filename)
    }

    @Test
    fun `test 2 - empty library state`() = runBlocking {
        val holder = createHolder()
        delay(150)

        val state = holder.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.isEmpty)
        assertEquals(0, state.recordings.size)
    }

    @Test
    fun `test 3 - excluding incomplete or missing recordings`() = runBlocking {
        // 1. In progress segment (incomplete)
        val inProgress = VideoSegment(
            id = "seg_in_prog",
            sessionId = "sess_1",
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            mediaLocation = "/path/DASHCAM_tmp.mp4",
            status = SegmentStatus.IN_PROGRESS
        )
        // 2. Finalizing segment (incomplete)
        val finalizing = VideoSegment(
            id = "seg_finalizing",
            sessionId = "sess_1",
            sequenceNumber = 1,
            startTimestampUtc = 2000L,
            mediaLocation = "/path/DASHCAM_fin.mp4",
            status = SegmentStatus.FINALIZING
        )
        // 3. Completed segment but file missing on disk
        val missingFile = VideoSegment(
            id = "seg_missing",
            sessionId = "sess_1",
            sequenceNumber = 2,
            startTimestampUtc = 3000L,
            mediaLocation = "/path/DASHCAM_missing.mp4",
            status = SegmentStatus.COMPLETED
        )
        // 4. Completed valid segment with file on disk
        val valid = VideoSegment(
            id = "seg_valid",
            sessionId = "sess_1",
            sequenceNumber = 3,
            startTimestampUtc = 4000L,
            mediaLocation = "/path/DASHCAM_valid.mp4",
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 10_000_000L,
            durationMs = 30_000L
        )
        existingFiles.add("/path/DASHCAM_valid.mp4")

        mockStorageRepo.segments.addAll(listOf(inProgress, finalizing, missingFile, valid))

        val holder = createHolder()
        delay(150)

        val state = holder.uiState.value
        assertEquals(1, state.recordings.size)
        assertEquals("seg_valid", state.recordings[0].id)
    }

    @Test
    fun `test 4 - displaying recording metadata accurately`() = runBlocking {
        val session = RecordingSession(
            id = "sess_meta",
            startTimestampUtc = 1000L,
            trigger = RecordingTrigger.MANUAL,
            configuration = RecordingConfiguration(resolution = VideoResolution.R_1080P)
        )
        mockStorageRepo.sessions[session.id] = session

        val segment = VideoSegment(
            id = "seg_meta",
            sessionId = session.id,
            sequenceNumber = 2,
            startTimestampUtc = 1700000000000L,
            mediaLocation = "/storage/DASHCAM_20261102_test.mp4",
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 85_500_000L,
            durationMs = 90_000L, // 1 min 30 sec
            isProtected = true
        )
        existingFiles.add("/storage/DASHCAM_20261102_test.mp4")
        mockStorageRepo.segments.add(segment)

        val holder = createHolder()
        delay(150)

        val item = holder.uiState.value.recordings[0]
        assertEquals("1080p", item.resolution)
        assertEquals("01:30", item.formattedDuration)
        assertTrue(item.isProtected)
        assertTrue(item.formattedFileSize.contains("MB"))
        assertEquals("DASHCAM_20261102_test.mp4", item.filename)
    }

    @Test
    fun `test 5 - opening selected recording for playback`() = runBlocking {
        val segment = VideoSegment(
            id = "seg_play",
            sessionId = "sess_1",
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            mediaLocation = "/path/DASHCAM_play.mp4",
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 10_000_000L,
            durationMs = 15_000L
        )
        existingFiles.add("/path/DASHCAM_play.mp4")
        mockStorageRepo.segments.add(segment)

        val holder = createHolder()
        delay(150)

        val item = holder.uiState.value.recordings[0]
        holder.selectRecordingForPlayback(item)

        val state = holder.uiState.value
        assertNotNull(state.selectedRecordingForPlayback)
        assertEquals("seg_play", state.selectedRecordingForPlayback?.id)

        holder.dismissPlayback()
        assertNull(holder.uiState.value.selectedRecordingForPlayback)
    }

    @Test
    fun `test 6 - playback failure handling when file becomes unavailable`() = runBlocking {
        val segment = VideoSegment(
            id = "seg_fail",
            sessionId = "sess_1",
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            mediaLocation = "/path/DASHCAM_gone.mp4",
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 10_000_000L
        )
        // File initially existed during list load
        existingFiles.add("/path/DASHCAM_gone.mp4")
        mockStorageRepo.segments.add(segment)

        val holder = createHolder()
        delay(150)

        val item = holder.uiState.value.recordings[0]
        // File gets deleted before playback selection
        existingFiles.remove("/path/DASHCAM_gone.mp4")

        holder.selectRecordingForPlayback(item)
        val state = holder.uiState.value

        assertNull(state.selectedRecordingForPlayback)
        assertNotNull(state.errorMessage)
        assertTrue(state.errorMessage!!.contains("missing or unavailable"))
    }

    @Test
    fun `test 7 - deletion confirmation flow`() = runBlocking {
        val segment = VideoSegment(
            id = "seg_del",
            sessionId = "sess_1",
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            mediaLocation = "/path/DASHCAM_del.mp4",
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 5_000_000L,
            isProtected = false
        )
        existingFiles.add("/path/DASHCAM_del.mp4")
        mockStorageRepo.segments.add(segment)

        val holder = createHolder()
        delay(150)

        val item = holder.uiState.value.recordings[0]

        // 1. Request deletion prompts confirmation dialog
        holder.requestDelete(item)
        assertEquals("seg_del", holder.uiState.value.deleteConfirmationItem?.id)

        // 2. Dismissing clears confirmation dialog without deleting
        holder.dismissDeleteConfirmation()
        assertNull(holder.uiState.value.deleteConfirmationItem)
        assertEquals(1, holder.uiState.value.recordings.size)
    }

    @Test
    fun `test 8 - successful deletion and library refresh`() = runBlocking {
        val segment = VideoSegment(
            id = "seg_del",
            sessionId = "sess_1",
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            mediaLocation = "/path/DASHCAM_del.mp4",
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 5_000_000L,
            isProtected = false
        )
        existingFiles.add("/path/DASHCAM_del.mp4")
        mockStorageRepo.segments.add(segment)

        val holder = createHolder()
        delay(150)

        val item = holder.uiState.value.recordings[0]
        holder.requestDelete(item)
        holder.confirmDelete()
        delay(200)

        val state = holder.uiState.value
        assertNull(state.deleteConfirmationItem)
        assertEquals(0, state.recordings.size)
        assertTrue(state.isEmpty)
    }

    @Test
    fun `test 9 - protected recording deletion prevention`() = runBlocking {
        val protectedSegment = VideoSegment(
            id = "seg_prot",
            sessionId = "sess_1",
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            mediaLocation = "/path/DASHCAM_prot.mp4",
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 5_000_000L,
            isProtected = true
        )
        existingFiles.add("/path/DASHCAM_prot.mp4")
        mockStorageRepo.segments.add(protectedSegment)

        val holder = createHolder()
        delay(150)

        val item = holder.uiState.value.recordings[0]
        holder.requestDelete(item)

        val state = holder.uiState.value
        // Must NOT show standard unprotected confirmation dialog
        assertNull(state.deleteConfirmationItem)
        // Must prompt with explicit protected confirmation dialog (FR-07)
        assertNotNull(state.deleteProtectedConfirmationItem)
        assertEquals("seg_prot", state.deleteProtectedConfirmationItem?.id)
    }

    @Test
    fun `test 10 - active recording deletion prevention`() = runBlocking {
        val activeSegment = VideoSegment(
            id = "seg_active",
            sessionId = "sess_active",
            sequenceNumber = 0,
            startTimestampUtc = 1000L,
            mediaLocation = "/path/DASHCAM_active.mp4",
            status = SegmentStatus.COMPLETED,
            fileSizeBytes = 5_000_000L,
            isProtected = false
        )
        existingFiles.add("/path/DASHCAM_active.mp4")
        mockStorageRepo.segments.add(activeSegment)

        // Mark segment as active in provider
        activeSegmentIds.add("seg_active")

        val holder = createHolder()
        delay(150)

        val item = holder.uiState.value.recordings[0]
        holder.requestDelete(item)

        val state = holder.uiState.value
        assertNull(state.deleteConfirmationItem)
        assertNotNull(state.policyAlertMessage)
        assertTrue(state.policyAlertMessage!!.contains("currently active or in progress"))
    }

    @Test
    fun `test 11 - storage repository errors surfaced in UI`() = runBlocking {
        mockStorageRepo.shouldFailGetRecordings = true

        val holder = createHolder()
        delay(150)

        val state = holder.uiState.value
        assertFalse(state.isLoading)
        assertNotNull(state.errorMessage)
        assertTrue(state.errorMessage!!.contains("Database query failure"))
    }

    @Test
    fun `test 12 - player state and resource cleanup`() = runBlocking {
        // Test player state holder lifecycle and resource cleanup
        val playerHolder = VideoPlayerStateHolder(
            filePath = "/non_existent.mp4",
            coroutineScope = testScope
        )

        // Initial state
        val initialState = playerHolder.uiState.value
        assertTrue(initialState.isPreparing)

        // Clean release
        playerHolder.release()
        assertFalse(playerHolder.uiState.value.isPlaying)
    }

    // --- In-memory Fake Storage Repository for Testing ---
    private class FakeRecordingStorageRepository : RecordingStorageRepository {
        val segments = mutableListOf<VideoSegment>()
        val sessions = mutableMapOf<String, RecordingSession>()
        var shouldFailGetRecordings = false

        override fun allocateStagingDestination(sequenceNumber: Int, timestampUtc: Long): AppResult<File> =
            AppResult.Success(File("/tmp/staging.tmp.mp4"))

        override fun finalizeSegmentFile(stagingFile: File, isSuccessful: Boolean): AppResult<File> =
            AppResult.Success(File("/tmp/final.mp4"))

        override suspend fun registerFinalizedSegment(
            session: RecordingSession,
            segment: VideoSegment,
            finalizedFile: File
        ): AppResult<VideoSegment> {
            segments.add(segment)
            sessions[session.id] = session
            return AppResult.Success(segment)
        }

        override suspend fun getRecordings(): AppResult<List<VideoSegment>> {
            if (shouldFailGetRecordings) {
                return AppResult.Failure(AppError.StorageUnavailable("Database query failure"))
            }
            return AppResult.Success(segments.toList())
        }

        override suspend fun getRecording(segmentId: String): AppResult<VideoSegment?> =
            AppResult.Success(segments.find { it.id == segmentId })

        override suspend fun getSession(sessionId: String): AppResult<RecordingSession?> =
            AppResult.Success(sessions[sessionId])

        override suspend fun markProtected(segmentId: String, isProtected: Boolean): AppResult<Unit> {
            val idx = segments.indexOfFirst { it.id == segmentId }
            if (idx >= 0) {
                segments[idx] = segments[idx].copy(isProtected = isProtected)
            }
            return AppResult.Success(Unit)
        }

        override suspend fun deleteSegment(
            segmentId: String,
            inUseSegmentIds: Set<String>,
            allowProtected: Boolean
        ): AppResult<Unit> {
            val seg = segments.find { it.id == segmentId }
                ?: return AppResult.Failure(AppError.StorageUnavailable("Not found"))
            if (seg.isProtected && !allowProtected) {
                return AppResult.Failure(AppError.StoragePolicyViolation("Protected"))
            }
            if (segmentId in inUseSegmentIds) {
                return AppResult.Failure(AppError.StoragePolicyViolation("In use"))
            }
            segments.removeAll { it.id == segmentId }
            return AppResult.Success(Unit)
        }

        override suspend fun protectRecentFootage(
            lookbackDurationMs: Long,
            onProtectActive: (() -> Boolean)?
        ): AppResult<ProtectRecentResult> {
            val now = System.currentTimeMillis()
            val cutoff = now - lookbackDurationMs
            val newlyProtected = mutableListOf<String>()
            for (i in segments.indices) {
                if (segments[i].startTimestampUtc >= cutoff) {
                    segments[i] = segments[i].copy(isProtected = true)
                    newlyProtected.add(segments[i].id)
                }
            }
            val active = onProtectActive?.invoke() ?: false
            return AppResult.Success(ProtectRecentResult(newlyProtected, newlyProtected.size, active, lookbackDurationMs))
        }

        override suspend fun getStorageMetrics(): AppResult<StorageUsageMetrics> =
            AppResult.Success(
                StorageUsageMetrics(
                    totalManagedBytes = segments.sumOf { it.fileSizeBytes },
                    availableBytes = 10_000_000_000L,
                    totalCapacityBytes = 64_000_000_000L,
                    totalSegmentsCount = segments.size,
                    protectedSegmentsCount = segments.count { it.isProtected }
                )
            )

        override suspend fun enforceRetention(inUseSegmentIds: Set<String>, additionalBytesNeeded: Long): AppResult<CleanupResult> =
            AppResult.Success(CleanupResult(0L, 0, 0L, 0L))

        override suspend fun reconcileStorage(activeSegmentIds: Set<String>): AppResult<ReconciliationReport> =
            AppResult.Success(ReconciliationReport(0, 0, 0, 0))

        override suspend fun hasSufficientSpaceToRecord(estimatedBytes: Long): Boolean = true
    }
}
