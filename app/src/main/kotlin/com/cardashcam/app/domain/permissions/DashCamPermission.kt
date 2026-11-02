package com.cardashcam.app.domain.permissions

/**
 * High-level permission identifiers for the CarDashCam application.
 */
enum class DashCamPermission {
    CAMERA,
    MICROPHONE,
    NOTIFICATIONS
}

/**
 * Immutable snapshot of runtime permissions relevant to dashcam recording.
 */
data class DashCamPermissionState(
    val hasCameraPermission: Boolean = false,
    val hasMicrophonePermission: Boolean = false,
    val hasNotificationPermission: Boolean = false,
    val isCameraPermanentlyDenied: Boolean = false,
    val isMicrophonePermanentlyDenied: Boolean = false
) {
    /**
     * Camera is the single mandatory prerequisite to operate the dashcam video pipeline.
     */
    val canRecordVideo: Boolean get() = hasCameraPermission

    /**
     * Audio capture requires both microphone permission and user setting opt-in.
     */
    fun canRecordAudio(isAudioSettingEnabled: Boolean): Boolean =
        hasMicrophonePermission && isAudioSettingEnabled
}

/**
 * Interface abstracting Android permission queries for deterministic unit testing.
 */
interface PermissionChecker {
    fun hasPermission(permission: DashCamPermission): Boolean
    fun shouldShowRationale(permission: DashCamPermission): Boolean
    fun getPermissionState(): DashCamPermissionState

    companion object {
        const val CAMERA_RATIONALE = "Camera permission is required to stream live video to the car mount viewfinder and record dashcam footage."
        const val MICROPHONE_RATIONALE = "Microphone permission allows recording in-cabin vehicle audio alongside dashcam video. You can decline to record silent video."
        const val NOTIFICATION_RATIONALE = "Notification permission enables background recording status and controls while the screen is off or navigation apps are active."
    }
}
