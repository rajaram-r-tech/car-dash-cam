package com.cardashcam.app.data.local.storage

/**
 * Configurable storage budget and safety margin policies for loop recording.
 *
 * @param maxStorageBytes Total disk space quota allocated to dashcam recordings (default: 10 GB).
 * @param minFreeSpaceBytes Absolute minimum free disk space reserved on the storage volume before recording halts (default: 2 GB).
 * @param targetHeadroomBytes Additional buffer space freed during cleanup to prevent immediate re-triggering (default: 500 MB).
 * @param warningThresholdBytes Free space threshold where warning notifications or UI alerts are triggered (default: 3 GB).
 */
data class StorageBudgetConfig(
    val maxStorageBytes: Long = DEFAULT_MAX_STORAGE_BYTES,
    val minFreeSpaceBytes: Long = DEFAULT_MIN_FREE_SPACE_BYTES,
    val targetHeadroomBytes: Long = DEFAULT_TARGET_HEADROOM_BYTES,
    val warningThresholdBytes: Long = DEFAULT_WARNING_THRESHOLD_BYTES,
    val isLoopRecordingEnabled: Boolean = true
) {
    companion object {
        const val DEFAULT_MAX_STORAGE_BYTES = 10L * 1024 * 1024 * 1024 // 10 GB
        const val DEFAULT_MIN_FREE_SPACE_BYTES = 2L * 1024 * 1024 * 1024 // 2 GB
        const val DEFAULT_TARGET_HEADROOM_BYTES = 500L * 1024 * 1024 // 500 MB
        const val DEFAULT_WARNING_THRESHOLD_BYTES = 3L * 1024 * 1024 * 1024 // 3 GB
    }
}

data class StorageUsageMetrics(
    val totalManagedBytes: Long,
    val availableBytes: Long,
    val totalCapacityBytes: Long,
    val totalSegmentsCount: Int,
    val protectedSegmentsCount: Int
) {
    val isNearCapacity: Boolean
        get() = availableBytes <= 3L * 1024 * 1024 * 1024

    val isCriticallyLow: Boolean
        get() = availableBytes <= 1L * 1024 * 1024 * 1024
}
