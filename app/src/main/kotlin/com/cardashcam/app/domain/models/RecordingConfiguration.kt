package com.cardashcam.app.domain.models

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult

enum class VideoResolution(val width: Int, val height: Int) {
    R_1080P(1920, 1080),
    R_720P(1280, 720)
}

enum class SpeedUnit {
    KMH,
    MPH
}

data class OverlayConfiguration(
    val includeTimestamp: Boolean = true,
    val includeSpeed: Boolean = true,
    val speedUnit: SpeedUnit = SpeedUnit.KMH,
    val includeCompass: Boolean = false
)

/**
 * Validated recording configuration parameters.
 * Default segment duration is 180 seconds (3 minutes).
 */
data class RecordingConfiguration(
    val resolution: VideoResolution = VideoResolution.R_1080P,
    val frameRate: Int = 30,
    val segmentDurationMinutes: Int = DEFAULT_SEGMENT_DURATION_MINUTES,
    val isAudioEnabled: Boolean = false,
    val overlays: OverlayConfiguration = OverlayConfiguration(),
    val segmentDurationSeconds: Int = segmentDurationMinutes * 60
) {
    companion object {
        const val DEFAULT_SEGMENT_DURATION_MINUTES = 3
        const val DEFAULT_SEGMENT_DURATION_SECONDS = 180
        val ALLOWED_STANDARD_DURATIONS_MINUTES = listOf(1, 3, 5, 10)
    }

    fun validate(): AppResult<Unit> {
        if (frameRate !in 15..60) {
            return AppResult.Failure(
                AppError.ConfigurationError("Unsupported frame rate: $frameRate. Must be between 15 and 60 fps.")
            )
        }
        if (segmentDurationSeconds <= 0) {
            return AppResult.Failure(
                AppError.ConfigurationError("Segment duration must be positive: $segmentDurationSeconds seconds.")
            )
        }
        if (segmentDurationSeconds !in 5..600) {
            return AppResult.Failure(
                AppError.ConfigurationError("Segment duration $segmentDurationSeconds seconds out of valid range (5-600s).")
            )
        }
        if (segmentDurationMinutes !in ALLOWED_STANDARD_DURATIONS_MINUTES && segmentDurationSeconds % 60 == 0) {
            return AppResult.Failure(
                AppError.ConfigurationError(
                    "Invalid segment duration: $segmentDurationMinutes minutes. Allowed standard choices: 1, 3, 5, 10."
                )
            )
        }
        return AppResult.Success(Unit)
    }
}
