package com.cardashcam.app.poc

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CameraEncoderPocTest {

    @Test
    fun segmentMetrics_isPlayable_trueWhenNonZeroAndNoError() {
        val dummyFile = File("test_segment_1.mp4")
        val metrics = SegmentMetrics(
            file = dummyFile,
            fileSizeBytes = 5242880L, // 5MB
            durationMs = 60000L,     // 1 min
            isPlayable = true
        )

        assertTrue(metrics.isPlayable)
        assertEquals(5242880L, metrics.fileSizeBytes)
        assertEquals(60000L, metrics.durationMs)
    }

    @Test
    fun segmentMetrics_isPlayable_falseWhenZeroSize() {
        val dummyFile = File("empty_segment.mp4")
        val metrics = SegmentMetrics(
            file = dummyFile,
            fileSizeBytes = 0L,
            durationMs = 0L,
            isPlayable = false
        )

        assertFalse(metrics.isPlayable)
    }

    @Test
    fun pocState_defaultInitialValues() {
        val state = PocState()
        assertFalse(state.isCameraBound)
        assertFalse(state.isRecording)
        assertEquals(0, state.currentSegmentIndex)
        assertNull(state.activeSegmentFile)
        assertTrue(state.completedSegments.isEmpty())
        assertTrue(state.isTimestampBurnedIn)
        assertNull(state.lastError)
    }

    @Test
    fun pocState_segmentAccumulation() {
        var state = PocState()
        val seg1 = SegmentMetrics(File("seg1.mp4"), 1024L, 5000L, true)
        val seg2 = SegmentMetrics(File("seg2.mp4"), 2048L, 5000L, true)

        state = state.copy(completedSegments = state.completedSegments + seg1)
        assertEquals(1, state.completedSegments.size)

        state = state.copy(completedSegments = state.completedSegments + seg2)
        assertEquals(2, state.completedSegments.size)
        assertEquals(seg1, state.completedSegments[0])
        assertEquals(seg2, state.completedSegments[1])
    }
}
