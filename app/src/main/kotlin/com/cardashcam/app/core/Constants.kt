package com.cardashcam.app.core

/**
 * Application-wide architectural constants.
 * All defaults are marked provisional per ADR-001 until finalized.
 */
object Constants {
    const val APPLICATION_NAME = "Car Dash Cam"
    const val MEDIA_RELATIVE_PATH = "DCIM/CarDashCam"
    const val DEFAULT_SEGMENT_DURATION_MINUTES = 3
    const val GPS_STALENESS_THRESHOLD_MS = 5000L
    const val POWER_DISCONNECT_GRACE_PERIOD_SEC = 30
    const val TARGET_FPS = 30
    const val STORAGE_CRITICAL_MINIMUM_MB = 1024L
    const val STORAGE_WARNING_MINIMUM_MB = 3072L
}
