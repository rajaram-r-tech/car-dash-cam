package com.cardashcam.app.power

import com.cardashcam.app.domain.power.CancellableTask
import com.cardashcam.app.domain.power.GracePeriodScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Production implementation of GracePeriodScheduler using Kotlin Coroutines delay.
 */
class CoroutineGracePeriodScheduler(
    private val scope: CoroutineScope
) : GracePeriodScheduler {

    override fun schedule(delayMillis: Long, action: suspend () -> Unit): CancellableTask {
        val job: Job = scope.launch {
            delay(delayMillis)
            action()
        }

        return object : CancellableTask {
            override fun cancel() {
                job.cancel()
            }

            override val isCancelled: Boolean
                get() = job.isCancelled
        }
    }
}
