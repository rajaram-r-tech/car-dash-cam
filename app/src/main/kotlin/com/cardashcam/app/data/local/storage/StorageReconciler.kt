package com.cardashcam.app.data.local.storage

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.contracts.RecordingMetadataRepository
import com.cardashcam.app.domain.models.SegmentStatus
import com.cardashcam.app.domain.models.VideoSegment
import com.cardashcam.app.recording.OutputFileManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class ReconciliationReport(
    val orphanedStagingFilesCleaned: Int,
    val unindexedFilesRecovered: Int,
    val missingFilesMarkedCorrupted: Int,
    val totalScannedFiles: Int
)

/**
 * Reconciles the local filesystem with persisted database records on startup or recovery.
 *
 * Guarantees:
 * 1. Stale temporary staging files (.tmp.mp4) left behind by killed processes are purged.
 * 2. Unregistered but valid .mp4 recordings on disk are safely recovered into the database.
 * 3. Database records referencing deleted files are flagged as CORRUPTED to prevent playback crashes.
 * 4. In-progress segments from dead sessions are cleanly terminated.
 */
class StorageReconciler(
    private val metadataRepository: RecordingMetadataRepository,
    private val storageDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun reconcile(activeSegmentIds: Set<String> = emptySet()): AppResult<ReconciliationReport> =
        withContext(ioDispatcher) {
            try {
                var orphanedStagingCleaned = 0
                var unindexedRecovered = 0
                var missingMarkedCorrupted = 0

                val diskFiles = storageDir.listFiles() ?: emptyArray()

                // Map of canonical absolute paths on disk
                val registeredSegmentsResult = metadataRepository.getAllSegments()
                val registeredSegments = when (registeredSegmentsResult) {
                    is AppResult.Success -> registeredSegmentsResult.data
                    is AppResult.Failure -> return@withContext registeredSegmentsResult
                }

                val registeredPaths = registeredSegments.mapNotNull { it.mediaLocation }.toSet()
                val registeredIds = registeredSegments.map { it.id }.toSet()

                // Phase 1: Reconcile disk files against database
                for (file in diskFiles) {
                    val name = file.name

                    if (name.endsWith(OutputFileManager.STAGING_SUFFIX)) {
                        // Orphaned staging file check
                        val isPartiallyActive = activeSegmentIds.any { id -> name.contains(id) }
                        if (!isPartiallyActive) {
                            if (file.length() > 0L) {
                                // Preserve partial footage as corrupted rather than silently deleting, avoiding false playback promises
                                val corruptName = name.replace(OutputFileManager.STAGING_SUFFIX, OutputFileManager.CORRUPT_SUFFIX)
                                val corruptFile = File(storageDir, corruptName)
                                file.renameTo(corruptFile)
                            } else {
                                file.delete()
                            }
                            orphanedStagingCleaned++
                        }
                    } else if (name.endsWith(OutputFileManager.FINAL_SUFFIX) &&
                        !name.endsWith(OutputFileManager.CORRUPT_SUFFIX)
                    ) {
                        // Check if registered in Room
                        val canonicalPath = file.absolutePath
                        if (canonicalPath !in registeredPaths && file.length() > 0L) {
                            // Recover unindexed completed MP4
                            val recoveredId = "rec_" + UUID.randomUUID().toString().take(8)
                            val recoveredSegment = VideoSegment(
                                id = recoveredId,
                                sessionId = "recovered_session",
                                sequenceNumber = 0,
                                startTimestampUtc = file.lastModified(),
                                endTimestampUtc = file.lastModified(),
                                mediaLocation = canonicalPath,
                                status = SegmentStatus.RECOVERED,
                                fileSizeBytes = file.length(),
                                durationMs = 0L,
                                isProtected = false
                            )
                            metadataRepository.saveSegment(recoveredSegment)
                            unindexedRecovered++
                        }
                    }
                }

                // Phase 2: Reconcile database records against disk files
                for (segment in registeredSegments) {
                    val location = segment.mediaLocation

                    if (segment.status == SegmentStatus.IN_PROGRESS || segment.status == SegmentStatus.FINALIZING) {
                        if (segment.id !in activeSegmentIds) {
                            // Dead session segment
                            if (location != null && File(location).exists() && File(location).length() > 0L) {
                                if (location.endsWith(OutputFileManager.STAGING_SUFFIX)) {
                                    val corruptFile = File(storageDir, File(location).name.replace(OutputFileManager.STAGING_SUFFIX, OutputFileManager.CORRUPT_SUFFIX))
                                    File(location).renameTo(corruptFile)
                                    metadataRepository.saveSegment(
                                        segment.copy(
                                            mediaLocation = corruptFile.absolutePath,
                                            status = SegmentStatus.CORRUPTED
                                        )
                                    )
                                } else {
                                    metadataRepository.saveSegment(segment.copy(status = SegmentStatus.RECOVERED))
                                }
                            } else {
                                metadataRepository.saveSegment(segment.copy(status = SegmentStatus.CORRUPTED))
                            }
                        }
                    } else if (segment.status == SegmentStatus.COMPLETED || segment.status == SegmentStatus.RECOVERED) {
                        if (location != null && !File(location).exists()) {
                            // File was deleted from filesystem; flag record as corrupted
                            metadataRepository.saveSegment(segment.copy(status = SegmentStatus.CORRUPTED))
                            missingMarkedCorrupted++
                        }
                    }
                }

                AppResult.Success(
                    ReconciliationReport(
                        orphanedStagingFilesCleaned = orphanedStagingCleaned,
                        unindexedFilesRecovered = unindexedRecovered,
                        missingFilesMarkedCorrupted = missingMarkedCorrupted,
                        totalScannedFiles = diskFiles.size
                    )
                )
            } catch (e: Exception) {
                AppResult.Failure(AppError.StorageUnavailable("Storage reconciliation failed: ${e.message}"))
            }
        }
}
