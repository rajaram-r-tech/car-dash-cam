package com.cardashcam.app.data.local.storage

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.contracts.RecordingMetadataRepository
import com.cardashcam.app.domain.models.SegmentStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class CleanupResult(
    val freedBytes: Long,
    val deletedSegmentsCount: Int,
    val remainingManagedBytes: Long,
    val remainingAvailableBytes: Long
)

/**
 * Executes storage retention and oldest-first loop recording eviction.
 *
 * Invariants:
 * 1. Protected footage is NEVER deleted automatically under any circumstances.
 * 2. Active, staging, or finalizing segments are strictly excluded from eviction.
 * 3. Eviction runs strictly from oldest to newest based on capture timestamp.
 * 4. Concurrent cleanups are serialized via Mutex; operations are idempotent.
 * 5. If storage cannot be reclaimed without deleting protected footage, an explicit
 *    StorageFull error is returned rather than violating protection guarantees.
 */
class LoopRecordingManager(
    private val metadataRepository: RecordingMetadataRepository,
    private val storageDir: File,
    private val budgetConfig: StorageBudgetConfig = StorageBudgetConfig(),
    private val freeSpaceProvider: (File) -> Long = { it.usableSpace },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val cleanupMutex = Mutex()

    suspend fun enforceRetention(
        inUseSegmentIds: Set<String> = emptySet(),
        additionalBytesNeeded: Long = 0L
    ): AppResult<CleanupResult> = cleanupMutex.withLock {
        withContext(ioDispatcher) {
            try {
                var currentManagedBytes = when (val res = metadataRepository.getTotalManagedBytes()) {
                    is AppResult.Success -> res.data
                    is AppResult.Failure -> return@withContext res
                }

                var currentAvailableBytes = freeSpaceProvider(storageDir)

                val needsStorageCapCleanup = (currentManagedBytes + additionalBytesNeeded) > budgetConfig.maxStorageBytes
                val needsFreeSpaceCleanup = (currentAvailableBytes - additionalBytesNeeded) < budgetConfig.minFreeSpaceBytes

                if (!needsStorageCapCleanup && !needsFreeSpaceCleanup) {
                    return@withContext AppResult.Success(
                        CleanupResult(
                            freedBytes = 0L,
                            deletedSegmentsCount = 0,
                            remainingManagedBytes = currentManagedBytes,
                            remainingAvailableBytes = currentAvailableBytes
                        )
                    )
                }

                // If loop recording is disabled by user configuration, do not delete existing recordings
                if (!budgetConfig.isLoopRecordingEnabled) {
                    return@withContext AppResult.Failure(
                        AppError.StorageFull(
                            "Loop recording is disabled. Automatic deletion of older recordings is suspended. " +
                            "Existing recordings are preserved."
                        )
                    )
                }

                val targetManagedBytes = (budgetConfig.maxStorageBytes - budgetConfig.targetHeadroomBytes).coerceAtLeast(0L)
                val targetAvailableBytes = budgetConfig.minFreeSpaceBytes + budgetConfig.targetHeadroomBytes + additionalBytesNeeded

                var freedBytes = 0L
                var deletedCount = 0

                val candidatesResult = metadataRepository.getOldestEligibleSegments(limit = 200)
                val candidates = when (candidatesResult) {
                    is AppResult.Success -> candidatesResult.data
                    is AppResult.Failure -> return@withContext candidatesResult
                }

                for (segment in candidates) {
                    // Invariant 1: Protected footage is NEVER eligible for loop deletion
                    if (segment.isProtected) {
                        continue
                    }

                    // Invariant 2: Active or staging segments are strictly excluded
                    if (segment.id in inUseSegmentIds) {
                        continue
                    }

                    // Only completed, corrupted, or recovered segments can be evicted
                    if (segment.status != SegmentStatus.COMPLETED &&
                        segment.status != SegmentStatus.CORRUPTED &&
                        segment.status != SegmentStatus.RECOVERED
                    ) {
                        continue
                    }

                    // Live re-verification: Ensure segment was not concurrently protected during cleanup run
                    val freshRecord = when (val checkRes = metadataRepository.getSegment(segment.id)) {
                        is AppResult.Success -> checkRes.data
                        is AppResult.Failure -> null
                    }
                    if (freshRecord == null || freshRecord.isProtected) {
                        continue
                    }

                    val mediaPath = freshRecord.mediaLocation
                    var fileDeleted = false
                    var bytesFreedForFile = 0L

                    if (mediaPath != null) {
                        val file = File(mediaPath)
                        if (file.exists()) {
                            val fileSize = file.length()
                            if (file.delete()) {
                                fileDeleted = true
                                bytesFreedForFile = if (fileSize > 0) fileSize else segment.fileSizeBytes
                            }
                        } else {
                            // File was already removed externally; clean up orphan metadata
                            fileDeleted = true
                            bytesFreedForFile = segment.fileSizeBytes
                        }
                    } else {
                        fileDeleted = true
                    }

                    if (fileDeleted) {
                        metadataRepository.deleteSegment(segment.id)
                        freedBytes += bytesFreedForFile
                        deletedCount++
                        currentManagedBytes = (currentManagedBytes - bytesFreedForFile).coerceAtLeast(0L)
                        currentAvailableBytes += bytesFreedForFile

                        // Check if retention targets are satisfied
                        val managedOk = currentManagedBytes <= targetManagedBytes
                        val availableOk = currentAvailableBytes >= targetAvailableBytes

                        if (managedOk && availableOk) {
                            break
                        }
                    }
                }

                // If available space is still below critical reserve or managed quota exceeded
                if (currentAvailableBytes < budgetConfig.minFreeSpaceBytes || currentManagedBytes > budgetConfig.maxStorageBytes) {
                    return@withContext AppResult.Failure(
                        AppError.StorageFull(
                            "Storage budget cannot be satisfied: available=${currentAvailableBytes / 1024 / 1024}MB (min required=${budgetConfig.minFreeSpaceBytes / 1024 / 1024}MB). " +
                                    "All remaining footage is protected or in use."
                        )
                    )
                }

                AppResult.Success(
                    CleanupResult(
                        freedBytes = freedBytes,
                        deletedSegmentsCount = deletedCount,
                        remainingManagedBytes = currentManagedBytes,
                        remainingAvailableBytes = currentAvailableBytes
                    )
                )
            } catch (e: Exception) {
                AppResult.Failure(AppError.StorageUnavailable("Loop recording retention failed: ${e.message}"))
            }
        }
    }
}
