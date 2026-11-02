package com.cardashcam.app.domain.power

import kotlinx.coroutines.flow.StateFlow

/**
 * Abstraction for detecting and querying the device's external charging state.
 */
interface ChargingStateDetector {
    /**
     * Observable stream of real-time charging status updates.
     */
    val chargingStatus: StateFlow<ChargingStatus>

    /**
     * Synchronously queries the current battery/charging status from the system.
     */
    fun queryCurrentStatus(): ChargingStatus

    /**
     * Begins listening for dynamic power connect/disconnect broadcasts.
     */
    fun startMonitoring()

    /**
     * Stops listening and cleans up any registered platform receivers.
     */
    fun stopMonitoring()
}
