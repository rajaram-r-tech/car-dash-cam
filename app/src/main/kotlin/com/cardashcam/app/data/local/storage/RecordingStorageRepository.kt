package com.cardashcam.app.data.local.storage

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.contracts.RecordingMetadataRepository
import com.cardashcam.app.domain.models.RecordingSession
import com.cardashcam.app.domain.models.SegmentStatus
import com.cardashcam.app.domain.models.VideoSegment
import com.cardashcam.app.recording.OutputFileManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Storage repository interface coordinating physical disk storage, Room metadata,
 * retention policy, and startup reconciliation.
 */
data class ProtectRecentResult(
    val protectedSegmentIds: List<String>,
    val protectedCount: Int,
    val activeSegmentProtected: Boolean,
    val lookbackDurationMs: Long
)

interface RecordingStorageRepository {
    fun allocateStagingDestination(sequenceNumber: Int, timestampUtc: Long = System.currentTimeMillis()): AppResult<File>
    fun finalizeSegmentFile(stagingFile: File, isSuccessful: Boolean): AppResult<File>
    suspend fun registerFinalizedSegment(session: RecordingSession, segment: VideoSegment, finalizedFile: File): AppResult<VideoSegment>
    suspend fun getRecordings(): AppResult<List<VideoSegment>>
    suspend fun getRecording(segmentId: String): AppResult<VideoSegment?>
    suspend fun getSession(sessionId: String): AppResult<RecordingSession?>
    suspend fun markProtected(segmentId: String, isProtected: Boolean): AppResult<Unit>
    suspend fun deleteSegment(segmentId: String, inUseSegmentIds: Set<String> = emptySet(), allowProtected: Boolean = false): AppResult<Unit>
    suspend fun protectRecentFootage(lookbackDurationMs: Long = 10 * 60 * 1000L, onProtectActive: (() -> Boolean)? = null): AppResult<ProtectRecentResult>
    suspend fun getStorageMetrics(): AppResult<StorageUsageMetrics>
    suspend fun enforceRetention(inUseSegmentIds: Set<String> = emptySet(), additionalBytesNeeded: Long = 0L): AppResult<CleanupResult>
    suspend fun reconcileStorage(activeSegmentIds: Set<String> = emptySet()): AppResult<ReconciliationReport>
    suspend fun hasSufficientSpaceToRecord(estimatedBytes: Long = 50L * 1024 * 1024): Boolean
}

class ProductionRecordingStorageRepository(
    private val outputFileManager: OutputFileManager,
    private val metadataRepository: RecordingMetadataRepository,
    private val storageDir: File,
    private val budgetConfig: StorageBudgetConfig = StorageBudgetConfig(),
    private val loopRecordingManager: LoopRecordingManager = LoopRecordingManager(
        metadataRepository = metadataRepository,
        storageDir = storageDir,
        budgetConfig = budgetConfig
    ),
    private val reconciler: StorageReconciler = StorageReconciler(
        metadataRepository = metadataRepository,
        storageDir = storageDir
    ),
    private val freeSpaceProvider: (File) -> Long = { it.usableSpace },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : RecordingStorageRepository {

    override fun allocateStagingDestination(
        sequenceNumber: Int,
        timestampUtc: Long
    ): AppResult<File> {
        val freeBytes = freeSpaceProvider(storageDir)
        if (freeBytes < budgetConfig.minFreeSpaceBytes) {
            return AppResult.Failure(
                AppError.StorageFull(
                    "Free space critically low: ${freeBytes / 1024 / 1024}MB available (min required: ${budgetConfig.minFreeSpaceBytes / 1024 / 1024}MB)"
                )
            )
        }
        return outputFileManager.createStagingFile(sequenceNumber, timestampUtc)
    }

    override fun finalizeSegmentFile(stagingFile: File, isSuccessful: Boolean): AppResult<File> {
        return outputFileManager.finalizeFile(stagingFile, isSuccessful)
    }

    override suspend fun registerFinalizedSegment(
        session: RecordingSession,
        segment: VideoSegment,
        finalizedFile: File
    ): AppResult<VideoSegment> = withContext(ioDispatcher) {
        if (!finalizedFile.exists() || finalizedFile.length() == 0L) {
            return@withContext AppResult.Failure(
                AppError.StorageUnavailable("Finalized file is missing or empty: ${finalizedFile.absolutePath}")
            )
        }

        // 1. Ensure parent session is persisted
        metadataRepository.saveSession(session)

        // 2. Persist finalized segment with actual file size
        val updatedSegment = segment.copy(
            mediaLocation = finalizedFile.absolutePath,
            fileSizeBytes = finalizedFile.length(),
            status = SegmentStatus.COMPLETED
        )

        when (val saveResult = metadataRepository.saveSegment(updatedSegment)) {
            is AppResult.Success -> AppResult.Success(updatedSegment)
            is AppResult.Failure -> saveResult
        }
    }

    override suspend fun getRecordings(): AppResult<List<VideoSegment>> = withContext(ioDispatcher) {
        metadataRepository.getAllSegments()
    }

    override suspend fun getRecording(segmentId: String): AppResult<VideoSegment?> = withContext(ioDispatcher) {
        metadataRepository.getSegment(segmentId)
    }

    override suspend fun getSession(sessionId: String): AppResult<RecordingSession?> = withContext(ioDispatcher) {
        metadataRepository.getSession(sessionId)
    }

    override suspend fun markProtected(segmentId: String, isProtected: Boolean): AppResult<Unit> = withContext(ioDispatcher) {
        metadataRepository.markSegmentProtected(segmentId, isProtected)
    }

    override suspend fun deleteSegment(
        segmentId: String,
        inUseSegmentIds: Set<String>,
        allowProtected: Boolean
    ): AppResult<Unit> = withContext(ioDispatcher) {
        val segmentResult = metadataRepository.getSegment(segmentId)
        val segment = when (segmentResult) {
            is AppResult.Success -> segmentResult.data
            is AppResult.Failure -> return@withContext segmentResult
        } ?: return@withContext AppResult.Failure(AppError.StorageUnavailable("Segment $segmentId not found"))

        // Invariant: Active or in-use recording deletion prevention
        if (segmentId in inUseSegmentIds || segment.status == SegmentStatus.IN_PROGRESS || segment.status == SegmentStatus.FINALIZING) {
            return@withContext AppResult.Failure(
                AppError.StoragePolicyViolation("Cannot delete segment currently being recorded or in use.")
            )
        }

        // Invariant: Protected recording deletion prevention unless explicit manual override (FR-07)
        if (segment.isProtected && !allowProtected) {
            return@withContext AppResult.Failure(
                AppError.StoragePolicyViolation("Cannot delete protected recording without explicit confirmation.")
            )
        }

        // Physically delete file if present
        segment.mediaLocation?.let { path ->
            val file = File(path)
            if (file.exists() && !file.delete()) {
                return@withContext AppResult.Failure(AppError.StorageUnavailable("Failed to delete media file from disk: $path"))
            }
        }

        metadataRepository.deleteSegment(segmentId)
    }

    override suspend fun protectRecentFootage(
        lookbackDurationMs: Long,
        onProtectActive: (() -> Boolean)?
    ): AppResult<ProtectRecentResult> = withContext(ioDispatcher) {
        val now = System.currentTimeMillis()
        val cutoff = now - lookbackDurationMs

        val allSegmentsResult = metadataRepository.getAllSegments()
        val segments = when (allSegmentsResult) {
            is AppResult.Success -> allSegmentsResult.data
            is AppResult.Failure -> return@withContext allSegmentsResult
        }

        // Candidates: Completed/recovered segments with startTimestamp >= cutoff or endTimestamp >= cutoff
        val eligible = segments.filter { seg ->
            (seg.status == SegmentStatus.COMPLETED || seg.status == SegmentStatus.RECOVERED) &&
                    ((seg.endTimestampUtc ?: seg.startTimestampUtc) >= cutoff || seg.startTimestampUtc >= cutoff)
        }

        val newlyProtectedIds = mutableListOf<String>()
        for (seg in eligible) {
            if (!seg.isProtected) {
                when (val markRes = metadataRepository.markSegmentProtected(seg.id, true)) {
                    is AppResult.Success -> newlyProtectedIds.add(seg.id)
                    is AppResult.Failure -> return@withContext markRes
                }
            } else {
                newlyProtectedIds.add(seg.id)
            }
        }

        val activeProtected = onProtectActive?.invoke() ?: false

        AppResult.Success(
            ProtectRecentResult(
                protectedSegmentIds = newlyProtectedIds,
                protectedCount = newlyProtectedIds.size,
                activeSegmentProtected = activeProtected,
                lookbackDurationMs = lookbackDurationMs
            )
        )
    }

    override suspend fun getStorageMetrics(): AppResult<StorageUsageMetrics> = withContext(ioDispatcher) {
        val managedBytes = when (val res = metadataRepository.getTotalManagedBytes()) {
            is AppResult.Success -> res.data
            is AppResult.Failure -> return@withContext res
        }

        val allSegments = when (val res = metadataRepository.getAllSegments()) {
            is AppResult.Success -> res.data
            is AppResult.Failure -> return@withContext res
        }

        val available = freeSpaceProvider(storageDir)
        val totalCapacity = storageDir.totalSpace

        AppResult.Success(
            StorageUsageMetrics(
                totalManagedBytes = managedBytes,
                availableBytes = available,
                totalCapacityBytes = totalCapacity,
                totalSegmentsCount = allSegments.size,
                protectedSegmentsCount = allSegments.count { it.isProtected }
            )
        )
    }

    override suspend fun enforceRetention(
        inUseSegmentIds: Set<String>,
        additionalBytesNeeded: Long
    ): AppResult<CleanupResult> {
        return loopRecordingManager.enforceRetention(inUseSegmentIds, additionalBytesNeeded)
    }

    override suspend fun reconcileStorage(activeSegmentIds: Set<String>): AppResult<ReconciliationReport> {
        return reconciler.reconcile(activeSegmentIds)
    }

    override suspend fun hasSufficientSpaceToRecord(estimatedBytes: Long): Boolean = withContext(ioDispatcher) {
        val freeBytes = freeSpaceProvider(storageDir)
        freeBytes >= (budgetConfig.minFreeSpaceBytes + estimatedBytes)
    }
}
