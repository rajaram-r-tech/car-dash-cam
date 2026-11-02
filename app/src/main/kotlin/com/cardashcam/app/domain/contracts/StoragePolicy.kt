package com.cardashcam.app.domain.contracts

import com.cardashcam.app.domain.models.SegmentStatus
import com.cardashcam.app.domain.models.VideoSegment

/**
 * Retention policy governing loop recording and storage management.
 */
interface StoragePolicy {
    /**
     * Determines whether a segment can be safely deleted to free up storage space.
     * Invariant: Any segment marked as protected/favourite is NEVER eligible for auto-deletion.
     */
    fun isEligibleForAutoDelete(segment: VideoSegment): Boolean
}

class DefaultStoragePolicy : StoragePolicy {
    override fun isEligibleForAutoDelete(segment: VideoSegment): Boolean {
        // Invariant 8: Protected footage is never implicitly marked eligible for loop deletion.
        if (segment.isProtected) {
            return false
        }
        // Only finalized, non-protected segments can be deleted
        return segment.status == SegmentStatus.COMPLETED || segment.status == SegmentStatus.CORRUPTED
    }
}
