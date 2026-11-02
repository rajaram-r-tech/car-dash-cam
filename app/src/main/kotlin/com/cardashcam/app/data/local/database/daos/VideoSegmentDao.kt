package com.cardashcam.app.data.local.database.daos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.cardashcam.app.data.local.database.entities.VideoSegmentEntity

@Dao
interface VideoSegmentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdate(segment: VideoSegmentEntity)

    @Query("SELECT * FROM video_segments WHERE id = :segmentId LIMIT 1")
    suspend fun getSegmentById(segmentId: String): VideoSegmentEntity?

    @Query("SELECT * FROM video_segments WHERE sessionId = :sessionId ORDER BY sequenceNumber ASC")
    suspend fun getSegmentsBySession(sessionId: String): List<VideoSegmentEntity>

    @Query("SELECT * FROM video_segments ORDER BY startTimestampUtc DESC")
    suspend fun getAllSegments(): List<VideoSegmentEntity>

    @Query("""
        SELECT * FROM video_segments 
        WHERE isProtected = 0 AND (status = 'COMPLETED' OR status = 'CORRUPTED' OR status = 'RECOVERED')
        ORDER BY startTimestampUtc ASC 
        LIMIT :limit
    """)
    suspend fun getOldestEligibleSegments(limit: Int): List<VideoSegmentEntity>

    @Query("UPDATE video_segments SET isProtected = :isProtected WHERE id = :segmentId")
    suspend fun updateProtection(segmentId: String, isProtected: Boolean): Int

    @Query("DELETE FROM video_segments WHERE id = :segmentId")
    suspend fun deleteSegment(segmentId: String): Int

    @Query("""
        SELECT COALESCE(SUM(fileSizeBytes), 0) FROM video_segments 
        WHERE status = 'COMPLETED' OR status = 'RECOVERED'
    """)
    suspend fun getTotalManagedBytes(): Long

    @Query("""
        SELECT COUNT(*) FROM video_segments 
        WHERE isProtected = 0 AND (status = 'COMPLETED' OR status = 'CORRUPTED' OR status = 'RECOVERED')
    """)
    suspend fun countEligibleForDeletion(): Int
}
