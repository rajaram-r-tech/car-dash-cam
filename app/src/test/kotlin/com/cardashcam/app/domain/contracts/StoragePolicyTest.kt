package com.cardashcam.app.domain.contracts

import com.cardashcam.app.domain.models.SegmentStatus
import com.cardashcam.app.domain.models.VideoSegment
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class StoragePolicyTest {

    private lateinit var storagePolicy: StoragePolicy

    @Before
    fun setUp() {
        storagePolicy = DefaultStoragePolicy()
    }

    private fun createSegment(status: SegmentStatus, isProtected: Boolean): VideoSegment {
        return VideoSegment(
            id = "seg-test",
            sessionId = "sess-test",
            sequenceNumber = 1,
            startTimestampUtc = 1000L,
            status = status,
            isProtected = isProtected
        )
    }

    @Test
    fun isEligibleForAutoDelete_protectedSegment_isNeverEligible() {
        // Invariant 8: Protected footage is never implicitly marked eligible for loop deletion.
        val protectedCompleted = createSegment(SegmentStatus.COMPLETED, isProtected = true)
        val protectedCorrupted = createSegment(SegmentStatus.CORRUPTED, isProtected = true)

        assertFalse(storagePolicy.isEligibleForAutoDelete(protectedCompleted))
        assertFalse(storagePolicy.isEligibleForAutoDelete(protectedCorrupted))
    }

    @Test
    fun isEligibleForAutoDelete_unprotectedCompleted_isEligible() {
        val unprotectedCompleted = createSegment(SegmentStatus.COMPLETED, isProtected = false)
        assertTrue(storagePolicy.isEligibleForAutoDelete(unprotectedCompleted))
    }

    @Test
    fun isEligibleForAutoDelete_unprotectedCorrupted_isEligible() {
        val unprotectedCorrupted = createSegment(SegmentStatus.CORRUPTED, isProtected = false)
        assertTrue(storagePolicy.isEligibleForAutoDelete(unprotectedCorrupted))
    }

    @Test
    fun isEligibleForAutoDelete_inProgressOrFinalizing_isNotEligible() {
        val inProgress = createSegment(SegmentStatus.IN_PROGRESS, isProtected = false)
        val finalizing = createSegment(SegmentStatus.FINALIZING, isProtected = false)

        assertFalse(storagePolicy.isEligibleForAutoDelete(inProgress))
        assertFalse(storagePolicy.isEligibleForAutoDelete(finalizing))
    }
}
