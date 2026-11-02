package com.cardashcam.app.domain.contracts

import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.RecordingSession
import com.cardashcam.app.domain.models.VideoSegment

/**
 * Domain persistence contract for recording session and segment metadata.
 * Does not depend directly on Android framework classes (Room/SQLite details are encapsulated).
 */
interface RecordingMetadataRepository {
    suspend fun saveSession(session: RecordingSession): AppResult<Unit>
    suspend fun saveSegment(segment: VideoSegment): AppResult<Unit>
    suspend fun markSegmentProtected(segmentId: String, isProtected: Boolean): AppResult<Unit>
    suspend fun getSession(sessionId: String): AppResult<RecordingSession?>
    suspend fun getSegmentsForSession(sessionId: String): AppResult<List<VideoSegment>>
    suspend fun getActiveSession(): AppResult<RecordingSession?>
    suspend fun getOldestEligibleSegments(limit: Int): AppResult<List<VideoSegment>>
    suspend fun deleteSegment(segmentId: String): AppResult<Unit> = AppResult.Success(Unit)
    suspend fun getAllSegments(): AppResult<List<VideoSegment>> = AppResult.Success(emptyList())
    suspend fun getSegment(segmentId: String): AppResult<VideoSegment?> = AppResult.Success(null)
    suspend fun getTotalManagedBytes(): AppResult<Long> = AppResult.Success(0L)
}
