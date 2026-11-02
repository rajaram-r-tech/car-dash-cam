package com.cardashcam.app.storage

import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.contracts.RecordingMetadataRepository
import com.cardashcam.app.domain.models.*
import org.junit.Assert.*
import org.junit.Test

class MemoryRecordingMetadataRepository : RecordingMetadataRepository {
    private val sessions = mutableMapOf<String, RecordingSession>()
    private val segments = mutableMapOf<String, VideoSegment>()
    var failOnSave = false
    var failOnDelete = false

    override suspend fun saveSession(session: RecordingSession): AppResult<Unit> {
        if (failOnSave) return AppResult.Failure(com.cardashcam.app.core.AppError.StorageUnavailable("Simulated DB save failure"))
        sessions[session.id] = session
        return AppResult.Success(Unit)
    }

    override suspend fun saveSegment(segment: VideoSegment): AppResult<Unit> {
        if (failOnSave) return AppResult.Failure(com.cardashcam.app.core.AppError.StorageUnavailable("Simulated DB save failure"))
        segments[segment.id] = segment
        return AppResult.Success(Unit)
    }

    override suspend fun markSegmentProtected(segmentId: String, isProtected: Boolean): AppResult<Unit> {
        if (failOnSave) return AppResult.Failure(com.cardashcam.app.core.AppError.StorageUnavailable("Simulated DB save failure"))
        val seg = segments[segmentId] ?: return AppResult.Failure(com.cardashcam.app.core.AppError.StorageUnavailable("Not found"))
        segments[segmentId] = seg.copy(isProtected = isProtected)
        return AppResult.Success(Unit)
    }

    override suspend fun getSession(sessionId: String): AppResult<RecordingSession?> {
        return AppResult.Success(sessions[sessionId])
    }

    override suspend fun getSegmentsForSession(sessionId: String): AppResult<List<VideoSegment>> {
        return AppResult.Success(segments.values.filter { it.sessionId == sessionId }.sortedBy { it.sequenceNumber })
    }

    override suspend fun getActiveSession(): AppResult<RecordingSession?> {
        return AppResult.Success(sessions.values.find { it.isActive })
    }

    override suspend fun getOldestEligibleSegments(limit: Int): AppResult<List<VideoSegment>> {
        val eligible = segments.values
            .filter { !it.isProtected && (it.status == SegmentStatus.COMPLETED || it.status == SegmentStatus.CORRUPTED || it.status == SegmentStatus.RECOVERED) }
            .sortedBy { it.startTimestampUtc }
            .take(limit)
        return AppResult.Success(eligible)
    }

    override suspend fun deleteSegment(segmentId: String): AppResult<Unit> {
        if (failOnDelete) return AppResult.Failure(com.cardashcam.app.core.AppError.StorageUnavailable("Simulated DB delete failure"))
        segments.remove(segmentId)
        return AppResult.Success(Unit)
    }

    override suspend fun getAllSegments(): AppResult<List<VideoSegment>> {
        return AppResult.Success(segments.values.sortedByDescending { it.startTimestampUtc })
    }

    override suspend fun getSegment(segmentId: String): AppResult<VideoSegment?> {
        return AppResult.Success(segments[segmentId])
    }

    override suspend fun getTotalManagedBytes(): AppResult<Long> {
        val total = segments.values
            .filter { it.status == SegmentStatus.COMPLETED || it.status == SegmentStatus.RECOVERED }
            .sumOf { it.fileSizeBytes }
        return AppResult.Success(total)
    }
}
