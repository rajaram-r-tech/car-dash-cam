package com.cardashcam.app.power

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight, zero-dependency tracker for observing whether the app currently has a visible window.
 */
object AppForegroundTracker : Application.ActivityLifecycleCallbacks {

    private val startedActivityCount = AtomicInteger(0)

    val isAppInForeground: Boolean
        get() = startedActivityCount.get() > 0

    override fun onActivityStarted(activity: Activity) {
        startedActivityCount.incrementAndGet()
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivityCount.decrementAndGet()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
