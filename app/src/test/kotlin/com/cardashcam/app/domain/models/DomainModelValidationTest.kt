package com.cardashcam.app.domain.models

import com.cardashcam.app.core.AppResult
import org.junit.Assert.*
import org.junit.Test

class DomainModelValidationTest {

    @Test
    fun recordingConfiguration_validDefaults_passesValidation() {
        val config = RecordingConfiguration()
        val result = config.validate()
        assertTrue(result is AppResult.Success)
        assertEquals(VideoResolution.R_1080P, config.resolution)
        assertEquals(30, config.frameRate)
        assertEquals(3, config.segmentDurationMinutes)
        assertFalse(config.isAudioEnabled)
        assertTrue(config.overlays.includeTimestamp)
        assertTrue(config.overlays.includeSpeed)
    }

    @Test
    fun recordingConfiguration_invalidFrameRate_failsValidation() {
        val configLow = RecordingConfiguration(frameRate = 10)
        assertTrue(configLow.validate() is AppResult.Failure)

        val configHigh = RecordingConfiguration(frameRate = 120)
        assertTrue(configHigh.validate() is AppResult.Failure)
    }

    @Test
    fun recordingConfiguration_invalidSegmentDuration_failsValidation() {
        val config = RecordingConfiguration(segmentDurationMinutes = 7)
        val result = config.validate()
        assertTrue(result is AppResult.Failure)
    }

    @Test
    fun recordingSession_immutabilityAndLifecycle() {
        val config = RecordingConfiguration()
        val session = RecordingSession(
            id = "sess-1",
            startTimestampUtc = 1000L,
            trigger = RecordingTrigger.MANUAL,
            configuration = config
        )
        assertTrue(session.isActive)
        assertEquals(0, session.segmentCount)

        val incremented = session.withIncrementedSegment()
        assertEquals(1, incremented.segmentCount)
        assertEquals(0, session.segmentCount) // immutability verified

        val finalized = incremented.finalized(2000L)
        assertFalse(finalized.isActive)
        assertEquals(2000L, finalized.endTimestampUtc)

        val failed = session.failed(RecordingError.CameraUnavailable("Disconnected"), 1500L)
        assertFalse(failed.isActive)
        assertNotNull(failed.failureInfo)
    }

    @Test
    fun videoSegment_lifecycleAndFinalization() {
        val segment = VideoSegment(
            id = "seg-1",
            sessionId = "sess-1",
            sequenceNumber = 1,
            startTimestampUtc = 1000L
        )
        assertEquals(SegmentStatus.IN_PROGRESS, segment.status)
        assertFalse(segment.isFinalized)
        assertFalse(segment.isProtected)

        val protectedSegment = segment.withProtected(true)
        assertTrue(protectedSegment.isProtected)
        assertFalse(segment.isProtected) // immutability verified

        val finalizing = segment.markFinalizing()
        assertEquals(SegmentStatus.FINALIZING, finalizing.status)

        val completed = finalizing.markCompleted(2000L, "DCIM/CarDashCam/clip.mp4", 5000000L, 60000L)
        assertEquals(SegmentStatus.COMPLETED, completed.status)
        assertTrue(completed.isFinalized)
        assertEquals("DCIM/CarDashCam/clip.mp4", completed.mediaLocation)
        assertEquals(5000000L, completed.fileSizeBytes)
        assertEquals(60000L, completed.durationMs)
    }
}
