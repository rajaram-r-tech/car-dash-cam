package com.cardashcam.app.data.local.database.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.cardashcam.app.domain.models.SegmentStatus
import com.cardashcam.app.domain.models.VideoSegment

@Entity(
    tableName = "video_segments",
    indices = [
        Index(value = ["sessionId"]),
        Index(value = ["startTimestampUtc"]),
        Index(value = ["isProtected", "status", "startTimestampUtc"])
    ]
)
data class VideoSegmentEntity(
    @PrimaryKey
    val id: String,
    val sessionId: String,
    val sequenceNumber: Int,
    val startTimestampUtc: Long,
    val endTimestampUtc: Long?,
    val mediaLocation: String?,
    val status: String,
    val fileSizeBytes: Long,
    val durationMs: Long,
    val isProtected: Boolean
) {
    fun toDomain(): VideoSegment {
        val statusEnum = try {
            SegmentStatus.valueOf(status)
        } catch (_: Exception) {
            SegmentStatus.CORRUPTED
        }

        return VideoSegment(
            id = id,
            sessionId = sessionId,
            sequenceNumber = sequenceNumber,
            startTimestampUtc = startTimestampUtc,
            endTimestampUtc = endTimestampUtc,
            mediaLocation = mediaLocation,
            status = statusEnum,
            fileSizeBytes = fileSizeBytes,
            durationMs = durationMs,
            isProtected = isProtected
        )
    }

    companion object {
        fun fromDomain(segment: VideoSegment): VideoSegmentEntity {
            return VideoSegmentEntity(
                id = segment.id,
                sessionId = segment.sessionId,
                sequenceNumber = segment.sequenceNumber,
                startTimestampUtc = segment.startTimestampUtc,
                endTimestampUtc = segment.endTimestampUtc,
                mediaLocation = segment.mediaLocation,
                status = segment.status.name,
                fileSizeBytes = segment.fileSizeBytes,
                durationMs = segment.durationMs,
                isProtected = segment.isProtected
            )
        }
    }
}
