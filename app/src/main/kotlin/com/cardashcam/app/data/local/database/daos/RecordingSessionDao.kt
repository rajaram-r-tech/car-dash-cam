package com.cardashcam.app.data.local.database.daos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.cardashcam.app.data.local.database.entities.RecordingSessionEntity

@Dao
interface RecordingSessionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdate(session: RecordingSessionEntity)

    @Query("SELECT * FROM recording_sessions WHERE id = :sessionId LIMIT 1")
    suspend fun getSessionById(sessionId: String): RecordingSessionEntity?

    @Query("SELECT * FROM recording_sessions WHERE endTimestampUtc IS NULL AND failureReason IS NULL LIMIT 1")
    suspend fun getActiveSession(): RecordingSessionEntity?

    @Query("SELECT * FROM recording_sessions ORDER BY startTimestampUtc DESC")
    suspend fun getAllSessions(): List<RecordingSessionEntity>

    @Query("DELETE FROM recording_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: String): Int
}
