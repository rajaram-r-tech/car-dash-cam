package com.cardashcam.app.domain.power

/**
 * Source of external power supply connected to the device.
 */
enum class PowerSource {
    NONE,
    AC,
    USB,
    WIRELESS,
    OTHER
}

/**
 * Immutable snapshot of the device's charging state.
 */
data class ChargingStatus(
    val isConnected: Boolean,
    val powerSource: PowerSource = PowerSource.NONE,
    val timestampUtc: Long = System.currentTimeMillis()
)

/**
 * Specific reason why automatic camera recording startup was prevented.
 */
sealed interface BlockedStartReason {
    /** Feature disabled in preferences. */
    data object AutoRecordingDisabled : BlockedStartReason

    /** Operating system restrictions prohibit camera start while app is in background. */
    data object AppInBackground : BlockedStartReason

    /** CAMERA permission is not granted by user. */
    data object CameraPermissionDenied : BlockedStartReason

    /** User manually stopped recording during the active power session. */
    data object ManualOverrideActive : BlockedStartReason

    /** The recording engine is currently in an unrecovered error state. */
    data class EngineInErrorState(val message: String) : BlockedStartReason
}

/**
 * Immutable state published by the AutoRecordingCoordinator.
 */
data class AutoRecordingState(
    val isPowerConnected: Boolean = false,
    val powerSource: PowerSource = PowerSource.NONE,
    val isGracePeriodActive: Boolean = false,
    val gracePeriodRemainingSeconds: Int = 0,
    val isManualOverrideActive: Boolean = false,
    val lastBlockedReason: BlockedStartReason? = null
)
