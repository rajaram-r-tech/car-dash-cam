package com.cardashcam.app.domain.models

/**
 * Trigger source for initiating a recording session.
 */
enum class RecordingTrigger {
    MANUAL,
    POWER_CONNECTED
}

/**
 * Immutable domain entity representing a dashcam recording session.
 * All timestamps are in UTC epoch milliseconds.
 */
data class RecordingSession(
    val id: String,
    val startTimestampUtc: Long,
    val endTimestampUtc: Long? = null,
    val trigger: RecordingTrigger,
    val configuration: RecordingConfiguration,
    val segmentCount: Int = 0,
    val failureInfo: RecordingError? = null
) {
    val isActive: Boolean
        get() = endTimestampUtc == null && failureInfo == null

    fun withIncrementedSegment(): RecordingSession =
        copy(segmentCount = segmentCount + 1)

    fun finalized(endTimestamp: Long): RecordingSession =
        copy(endTimestampUtc = endTimestamp)

    fun failed(error: RecordingError, endTimestamp: Long): RecordingSession =
        copy(endTimestampUtc = endTimestamp, failureInfo = error)
}
