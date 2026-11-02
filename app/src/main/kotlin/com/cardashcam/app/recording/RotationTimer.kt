package com.cardashcam.app.recording

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Timer contract for triggering segment rotations at configured durations.
 * Allows deterministic clock and scheduler injection for unit tests without real-time delays.
 */
interface RotationTimer {
    fun scheduleRotation(durationMs: Long, onRotate: suspend () -> Unit)
    fun cancel()
}

/**
 * Coroutine-based production implementation of RotationTimer.
 */
class CoroutineRotationTimer(
    private val scope: CoroutineScope
) : RotationTimer {
    private var rotationJob: Job? = null

    override fun scheduleRotation(durationMs: Long, onRotate: suspend () -> Unit) {
        cancel()
        rotationJob = scope.launch {
            delay(durationMs)
            onRotate()
        }
    }

    override fun cancel() {
        rotationJob?.cancel()
        rotationJob = null
    }
}

/**
 * No-op rotation timer for tests that do not need automatic timer firing.
 */
object NoOpRotationTimer : RotationTimer {
    override fun scheduleRotation(durationMs: Long, onRotate: suspend () -> Unit) {}
    override fun cancel() {}
}
