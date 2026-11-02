package com.cardashcam.app.data.local.database.entities

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.cardashcam.app.domain.models.OverlayConfiguration
import com.cardashcam.app.domain.models.RecordingConfiguration
import com.cardashcam.app.domain.models.RecordingError
import com.cardashcam.app.domain.models.RecordingSession
import com.cardashcam.app.domain.models.RecordingTrigger
import com.cardashcam.app.domain.models.SpeedUnit
import com.cardashcam.app.domain.models.VideoResolution

@Entity(tableName = "recording_sessions")
data class RecordingSessionEntity(
    @PrimaryKey
    val id: String,
    val startTimestampUtc: Long,
    val endTimestampUtc: Long?,
    val trigger: String,
    val resolution: String,
    val frameRate: Int,
    val segmentDurationMinutes: Int,
    val segmentDurationSeconds: Int,
    val isAudioEnabled: Boolean,
    val includeTimestamp: Boolean,
    val includeSpeed: Boolean,
    val speedUnit: String,
    val includeCompass: Boolean,
    val segmentCount: Int,
    val failureReason: String?
) {
    fun toDomain(): RecordingSession {
        val triggerEnum = try {
            RecordingTrigger.valueOf(trigger)
        } catch (_: Exception) {
            RecordingTrigger.MANUAL
        }

        val resEnum = try {
            VideoResolution.valueOf(resolution)
        } catch (_: Exception) {
            VideoResolution.R_1080P
        }

        val unitEnum = try {
            SpeedUnit.valueOf(speedUnit)
        } catch (_: Exception) {
            SpeedUnit.KMH
        }

        val config = RecordingConfiguration(
            resolution = resEnum,
            frameRate = frameRate,
            segmentDurationMinutes = segmentDurationMinutes,
            isAudioEnabled = isAudioEnabled,
            overlays = OverlayConfiguration(
                includeTimestamp = includeTimestamp,
                includeSpeed = includeSpeed,
                speedUnit = unitEnum,
                includeCompass = includeCompass
            ),
            segmentDurationSeconds = segmentDurationSeconds
        )

        val error = failureReason?.let { RecordingError.StorageUnavailable(it) }

        return RecordingSession(
            id = id,
            startTimestampUtc = startTimestampUtc,
            endTimestampUtc = endTimestampUtc,
            trigger = triggerEnum,
            configuration = config,
            segmentCount = segmentCount,
            failureInfo = error
        )
    }

    companion object {
        fun fromDomain(session: RecordingSession): RecordingSessionEntity {
            return RecordingSessionEntity(
                id = session.id,
                startTimestampUtc = session.startTimestampUtc,
                endTimestampUtc = session.endTimestampUtc,
                trigger = session.trigger.name,
                resolution = session.configuration.resolution.name,
                frameRate = session.configuration.frameRate,
                segmentDurationMinutes = session.configuration.segmentDurationMinutes,
                segmentDurationSeconds = session.configuration.segmentDurationSeconds,
                isAudioEnabled = session.configuration.isAudioEnabled,
                includeTimestamp = session.configuration.overlays.includeTimestamp,
                includeSpeed = session.configuration.overlays.includeSpeed,
                speedUnit = session.configuration.overlays.speedUnit.name,
                includeCompass = session.configuration.overlays.includeCompass,
                segmentCount = session.segmentCount,
                failureReason = session.failureInfo?.message
            )
        }
    }
}
