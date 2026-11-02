package com.cardashcam.app.domain.power

/**
 * Handle to a scheduled task that can be cancelled.
 */
interface CancellableTask {
    fun cancel()
    val isCancelled: Boolean
}

/**
 * Scheduler for delaying actions during the disconnect grace period.
 * Allows deterministic virtual-time execution in tests and coroutine delays in production.
 */
interface GracePeriodScheduler {
    /**
     * Schedules [action] to run after [delayMillis].
     * Returns a [CancellableTask] allowing early cancellation if power reconnects.
     */
    fun schedule(delayMillis: Long, action: suspend () -> Unit): CancellableTask
}
