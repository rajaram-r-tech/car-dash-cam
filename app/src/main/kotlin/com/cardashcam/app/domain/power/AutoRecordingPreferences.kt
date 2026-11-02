package com.cardashcam.app.domain.power

/**
 * Storage contract for persisting automatic recording user preferences.
 */
interface AutoRecordingPreferences {
    /**
     * Whether automatic recording is globally enabled when external power connects.
     */
    var isAutoRecordingEnabled: Boolean

    /**
     * Duration in seconds to continue recording after power disconnection before stopping.
     * Default: 30 seconds.
     */
    var disconnectGracePeriodSeconds: Int

    /**
     * Flag indicating the user explicitly commanded a stop while power remained connected.
     * Prevents automatic restart until power is physically disconnected or user triggers manual start.
     */
    var isManualStopOverrideActive: Boolean

    companion object {
        const val DEFAULT_GRACE_PERIOD_SECONDS = 30
    }
}
