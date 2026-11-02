package com.cardashcam.app.domain.models

/**
 * Domain-level error hierarchy representing all dashcam recording failure scenarios.
 * Designed to provide safe diagnostics without leaking personal/sensitive data.
 */
sealed class RecordingError(open val message: String) {
    data class PermissionMissing(val permissionName: String) :
        RecordingError("Required permission not granted: $permissionName")

    data class CameraUnavailable(val reason: String) :
        RecordingError("Camera hardware unavailable: $reason")

    data class EncoderInitializationFailed(val detail: String) :
        RecordingError("MediaCodec hardware encoder failed to initialize: $detail")

    data class StorageUnavailable(val detail: String) :
        RecordingError("Storage media unavailable or inaccessible: $detail")

    data class StorageExhausted(val availableBytes: Long, val requiredBytes: Long) :
        RecordingError("Storage critical threshold reached. Available: ${availableBytes / (1024 * 1024)}MB")

    data class SegmentFinalizationFailed(val segmentId: String, val detail: String) :
        RecordingError("Failed to finalize video segment $segmentId: $detail")

    data class RecordingInterrupted(val cause: String) :
        RecordingError("Recording interrupted: $cause")

    data class UnsupportedConfiguration(val detail: String) :
        RecordingError("Unsupported configuration: $detail")

    data class InvalidStateTransition(val fromState: String, val event: String) :
        RecordingError("Illegal transition attempted from $fromState with event $event")

    data class ThermalCritical(val statusLevel: Int) :
        RecordingError("Thermal critical threshold exceeded (level $statusLevel). Recording halted for device protection.")

    data class StaleCallback(val expectedSessionId: String, val actualSessionId: String) :
        RecordingError("Ignored stale callback from session $actualSessionId (active: $expectedSessionId)")

    data class Unknown(override val message: String, val causeThrowable: Throwable? = null) :
        RecordingError(message)
}
