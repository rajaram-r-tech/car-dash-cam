package com.cardashcam.app.domain.settings

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.storage.StorageBudgetConfig
import com.cardashcam.app.domain.models.OverlayConfiguration
import com.cardashcam.app.domain.models.RecordingConfiguration
import com.cardashcam.app.domain.models.VideoResolution
import com.cardashcam.app.domain.power.AutoRecordingPreferences

/**
 * Validated dashcam application settings model.
 * Defaults adhere strictly to project specifications:
 * - 1080p @ 30 FPS
 * - 3 minute segment duration (180s)
 * - Audio recording disabled by default
 * - Loop recording enabled (10 GB quota)
 * - Automatic recording on power connection enabled (30s grace period)
 */
data class DashCamSettings(
    val resolution: VideoResolution = DEFAULT_RESOLUTION,
    val frameRate: Int = DEFAULT_FRAME_RATE,
    val segmentDurationMinutes: Int = DEFAULT_SEGMENT_DURATION_MINUTES,
    val isAudioEnabled: Boolean = DEFAULT_AUDIO_ENABLED,
    val isLoopRecordingEnabled: Boolean = DEFAULT_LOOP_RECORDING_ENABLED,
    val maxStorageGigabytes: Int = DEFAULT_MAX_STORAGE_GB,
    val isAutoRecordingEnabled: Boolean = DEFAULT_AUTO_RECORDING_ENABLED,
    val disconnectGracePeriodSeconds: Int = DEFAULT_DISCONNECT_GRACE_PERIOD_SECONDS
) {
    companion object {
        val DEFAULT_RESOLUTION = VideoResolution.R_1080P
        const val DEFAULT_FRAME_RATE = 30
        const val DEFAULT_SEGMENT_DURATION_MINUTES = 3
        const val DEFAULT_AUDIO_ENABLED = false
        const val DEFAULT_LOOP_RECORDING_ENABLED = true
        const val DEFAULT_MAX_STORAGE_GB = 10
        const val DEFAULT_AUTO_RECORDING_ENABLED = true
        const val DEFAULT_DISCONNECT_GRACE_PERIOD_SECONDS = AutoRecordingPreferences.DEFAULT_GRACE_PERIOD_SECONDS

        val SUPPORTED_FRAME_RATES = listOf(24, 30, 60)
        val SUPPORTED_SEGMENT_DURATIONS_MINUTES = listOf(1, 3, 5, 10)
        val SUPPORTED_STORAGE_QUOTAS_GB = listOf(5, 10, 20, 50)
        val SUPPORTED_GRACE_PERIODS_SECONDS = listOf(0, 15, 30, 60)

        const val MIN_FRAME_RATE = 15
        const val MAX_FRAME_RATE = 60
        const val MIN_SEGMENT_DURATION_MINUTES = 1
        const val MAX_SEGMENT_DURATION_MINUTES = 10
        const val MIN_STORAGE_GB = 1
        const val MAX_STORAGE_GB = 500
        const val MIN_GRACE_PERIOD_SECONDS = 0
        const val MAX_GRACE_PERIOD_SECONDS = 300
    }

    /**
     * Converts to recording engine configuration.
     */
    fun toRecordingConfiguration(): RecordingConfiguration {
        return RecordingConfiguration(
            resolution = resolution,
            frameRate = frameRate,
            segmentDurationMinutes = segmentDurationMinutes,
            isAudioEnabled = isAudioEnabled,
            overlays = OverlayConfiguration()
        )
    }

    /**
     * Converts to storage loop retention budget configuration.
     */
    fun toStorageBudgetConfig(): StorageBudgetConfig {
        return StorageBudgetConfig(
            maxStorageBytes = maxStorageGigabytes.toLong() * 1024L * 1024L * 1024L,
            isLoopRecordingEnabled = isLoopRecordingEnabled
        )
    }

    /**
     * Validates settings and returns Failure if any value is out of specification bounds.
     */
    fun validate(): AppResult<Unit> {
        if (frameRate !in MIN_FRAME_RATE..MAX_FRAME_RATE) {
            return AppResult.Failure(
                AppError.ConfigurationError("Frame rate $frameRate out of valid range ($MIN_FRAME_RATE-$MAX_FRAME_RATE FPS)")
            )
        }
        if (segmentDurationMinutes !in MIN_SEGMENT_DURATION_MINUTES..MAX_SEGMENT_DURATION_MINUTES) {
            return AppResult.Failure(
                AppError.ConfigurationError("Segment duration $segmentDurationMinutes out of valid range ($MIN_SEGMENT_DURATION_MINUTES-$MAX_SEGMENT_DURATION_MINUTES minutes)")
            )
        }
        if (maxStorageGigabytes !in MIN_STORAGE_GB..MAX_STORAGE_GB) {
            return AppResult.Failure(
                AppError.ConfigurationError("Storage quota $maxStorageGigabytes GB out of range ($MIN_STORAGE_GB-$MAX_STORAGE_GB GB)")
            )
        }
        if (disconnectGracePeriodSeconds !in MIN_GRACE_PERIOD_SECONDS..MAX_GRACE_PERIOD_SECONDS) {
            return AppResult.Failure(
                AppError.ConfigurationError("Grace period $disconnectGracePeriodSeconds seconds out of range ($MIN_GRACE_PERIOD_SECONDS-$MAX_GRACE_PERIOD_SECONDS s)")
            )
        }
        return AppResult.Success(Unit)
    }

    /**
     * Sanitizes and normalizes potentially corrupt or out-of-range preference values to safe defaults.
     */
    fun sanitize(): DashCamSettings {
        val safeFps = if (frameRate in MIN_FRAME_RATE..MAX_FRAME_RATE) {
            if (frameRate in SUPPORTED_FRAME_RATES) frameRate else DEFAULT_FRAME_RATE
        } else {
            DEFAULT_FRAME_RATE
        }

        val safeDuration = if (segmentDurationMinutes in SUPPORTED_SEGMENT_DURATIONS_MINUTES) {
            segmentDurationMinutes
        } else {
            DEFAULT_SEGMENT_DURATION_MINUTES
        }

        val safeStorageGb = if (maxStorageGigabytes in MIN_STORAGE_GB..MAX_STORAGE_GB) {
            maxStorageGigabytes
        } else {
            DEFAULT_MAX_STORAGE_GB
        }

        val safeGrace = if (disconnectGracePeriodSeconds in MIN_GRACE_PERIOD_SECONDS..MAX_GRACE_PERIOD_SECONDS) {
            disconnectGracePeriodSeconds
        } else {
            DEFAULT_DISCONNECT_GRACE_PERIOD_SECONDS
        }

        return copy(
            frameRate = safeFps,
            segmentDurationMinutes = safeDuration,
            maxStorageGigabytes = safeStorageGb,
            disconnectGracePeriodSeconds = safeGrace
        )
    }
}
