package com.cardashcam.app.domain.power

/**
 * Evaluates whether the Android operating system and application state currently permit
 * camera recording to be initiated without throwing security or platform exceptions.
 */
interface CameraStartPermissionChecker {
    /** Whether the application currently has a visible, started UI window. */
    val isAppInForeground: Boolean

    /** Whether the user has granted Manifest.permission.CAMERA. */
    val hasCameraPermission: Boolean

    /**
     * Returns true if camera capture can be legally initiated at this exact instant.
     */
    fun canStartRecording(): Boolean

    /**
     * If [canStartRecording] is false, returns the specific [BlockedStartReason].
     */
    fun getBlockedReason(): BlockedStartReason?
}
