package com.cardashcam.app.domain.models

/**
 * Lifecycle and finalization status of an individual video segment.
 */
enum class SegmentStatus {
    IN_PROGRESS,
    FINALIZING,
    COMPLETED,
    CORRUPTED,
    RECOVERED
}

/**
 * Immutable domain representation of a recorded video segment file.
 * All timestamps are in UTC epoch milliseconds.
 */
data class VideoSegment(
    val id: String,
    val sessionId: String,
    val sequenceNumber: Int,
    val startTimestampUtc: Long,
    val endTimestampUtc: Long? = null,
    val mediaLocation: String? = null,
    val status: SegmentStatus = SegmentStatus.IN_PROGRESS,
    val fileSizeBytes: Long = 0L,
    val durationMs: Long = 0L,
    val isProtected: Boolean = false
) {
    val isFinalized: Boolean
        get() = status == SegmentStatus.COMPLETED ||
                status == SegmentStatus.CORRUPTED ||
                status == SegmentStatus.RECOVERED

    fun markFinalizing(): VideoSegment =
        copy(status = SegmentStatus.FINALIZING)

    fun markCompleted(
        endTimestamp: Long,
        mediaLocation: String,
        fileSizeBytes: Long,
        durationMs: Long
    ): VideoSegment = copy(
        endTimestampUtc = endTimestamp,
        mediaLocation = mediaLocation,
        fileSizeBytes = fileSizeBytes,
        durationMs = durationMs,
        status = SegmentStatus.COMPLETED
    )

    fun markCorrupted(endTimestamp: Long): VideoSegment =
        copy(endTimestampUtc = endTimestamp, status = SegmentStatus.CORRUPTED)

    fun withProtected(protected: Boolean): VideoSegment =
        copy(isProtected = protected)
}
