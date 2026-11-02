package com.cardashcam.app.data.local.repository

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.database.daos.RecordingSessionDao
import com.cardashcam.app.data.local.database.daos.VideoSegmentDao
import com.cardashcam.app.data.local.database.entities.RecordingSessionEntity
import com.cardashcam.app.data.local.database.entities.VideoSegmentEntity
import com.cardashcam.app.domain.contracts.RecordingMetadataRepository
import com.cardashcam.app.domain.models.RecordingSession
import com.cardashcam.app.domain.models.VideoSegment
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Production implementation of [RecordingMetadataRepository] backed by Room database.
 * Durable persistence across process restarts with zero in-memory drift.
 */
class RoomRecordingMetadataRepository(
    private val sessionDao: RecordingSessionDao,
    private val segmentDao: VideoSegmentDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : RecordingMetadataRepository {

    override suspend fun saveSession(session: RecordingSession): AppResult<Unit> = withContext(ioDispatcher) {
        try {
            val entity = RecordingSessionEntity.fromDomain(session)
            sessionDao.insertOrUpdate(entity)
            AppResult.Success(Unit)
        } catch (e: Exception) {
            AppResult.Failure(AppError.StorageUnavailable("Failed to save session metadata: ${e.message}"))
        }
    }

    override suspend fun saveSegment(segment: VideoSegment): AppResult<Unit> = withContext(ioDispatcher) {
        try {
            val entity = VideoSegmentEntity.fromDomain(segment)
            segmentDao.insertOrUpdate(entity)
            AppResult.Success(Unit)
        } catch (e: Exception) {
            AppResult.Failure(AppError.StorageUnavailable("Failed to save segment metadata: ${e.message}"))
        }
    }

    override suspend fun markSegmentProtected(segmentId: String, isProtected: Boolean): AppResult<Unit> =
        withContext(ioDispatcher) {
            try {
                val updatedRows = segmentDao.updateProtection(segmentId, isProtected)
                if (updatedRows > 0) {
                    AppResult.Success(Unit)
                } else {
                    AppResult.Failure(AppError.StorageUnavailable("Segment not found for protection update: $segmentId"))
                }
            } catch (e: Exception) {
                AppResult.Failure(AppError.StorageUnavailable("Failed to update protection status: ${e.message}"))
            }
        }

    override suspend fun getSession(sessionId: String): AppResult<RecordingSession?> = withContext(ioDispatcher) {
        try {
            val entity = sessionDao.getSessionById(sessionId)
            AppResult.Success(entity?.toDomain())
        } catch (e: Exception) {
            AppResult.Failure(AppError.StorageUnavailable("Failed to query session: ${e.message}"))
        }
    }

    override suspend fun getSegmentsForSession(sessionId: String): AppResult<List<VideoSegment>> =
        withContext(ioDispatcher) {
            try {
                val entities = segmentDao.getSegmentsBySession(sessionId)
                AppResult.Success(entities.map { it.toDomain() })
            } catch (e: Exception) {
                AppResult.Failure(AppError.StorageUnavailable("Failed to query segments for session: ${e.message}"))
            }
        }

    override suspend fun getActiveSession(): AppResult<RecordingSession?> = withContext(ioDispatcher) {
        try {
            val entity = sessionDao.getActiveSession()
            AppResult.Success(entity?.toDomain())
        } catch (e: Exception) {
            AppResult.Failure(AppError.StorageUnavailable("Failed to query active session: ${e.message}"))
        }
    }

    override suspend fun getOldestEligibleSegments(limit: Int): AppResult<List<VideoSegment>> =
        withContext(ioDispatcher) {
            try {
                val entities = segmentDao.getOldestEligibleSegments(limit)
                AppResult.Success(entities.map { it.toDomain() })
            } catch (e: Exception) {
                AppResult.Failure(AppError.StorageUnavailable("Failed to query oldest eligible segments: ${e.message}"))
            }
        }

    override suspend fun deleteSegment(segmentId: String): AppResult<Unit> = withContext(ioDispatcher) {
        try {
            val rows = segmentDao.deleteSegment(segmentId)
            if (rows > 0) {
                AppResult.Success(Unit)
            } else {
                AppResult.Failure(AppError.StorageUnavailable("Segment not found for deletion: $segmentId"))
            }
        } catch (e: Exception) {
            AppResult.Failure(AppError.StorageUnavailable("Failed to delete segment metadata: ${e.message}"))
        }
    }

    override suspend fun getAllSegments(): AppResult<List<VideoSegment>> = withContext(ioDispatcher) {
        try {
            val entities = segmentDao.getAllSegments()
            AppResult.Success(entities.map { it.toDomain() })
        } catch (e: Exception) {
            AppResult.Failure(AppError.StorageUnavailable("Failed to query all segments: ${e.message}"))
        }
    }

    override suspend fun getSegment(segmentId: String): AppResult<VideoSegment?> = withContext(ioDispatcher) {
        try {
            val entity = segmentDao.getSegmentById(segmentId)
            AppResult.Success(entity?.toDomain())
        } catch (e: Exception) {
            AppResult.Failure(AppError.StorageUnavailable("Failed to query segment: ${e.message}"))
        }
    }

    override suspend fun getTotalManagedBytes(): AppResult<Long> = withContext(ioDispatcher) {
        try {
            val bytes = segmentDao.getTotalManagedBytes()
            AppResult.Success(bytes)
        } catch (e: Exception) {
            AppResult.Failure(AppError.StorageUnavailable("Failed to calculate total managed bytes: ${e.message}"))
        }
    }
}
